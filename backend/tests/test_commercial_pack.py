import unittest

from app.services.gnb_v4 import commercial_pack, validate_claim
from rating_template import COMMERCIAL_TEMPLATE, score_project


class CommercialTests(unittest.TestCase):
    def test_occupancy(self):
        for occupant, caps in [('owner', [15,20,26,13,15,11]), ('tenant', [15,20,29,13,12,11])]:
            pack = commercial_pack()
            sections = pack["categories"]
            self.assertEqual([c["max_points"][occupant] for c in sections], caps)
            answers = {}
            for section in sections:
                section["max_points"] = section["max_points"][occupant]
                for row in section["criteria"]:
                    row["max_points"] = row["max_"+occupant]
                    self.assertTrue(all(row["documents"][stage] for stage in ("Precertification", "Certification")))
                    answers[row["id"]] = {"met": True, "claimed_points": row["max_points"]}
            self.assertEqual(len(answers), 45)
            self.assertEqual(sum(a["claimed_points"] == 0 for a in answers.values()), 12)
            project = {"template_snapshot": dict(pack, total_max=100), "responses": answers}
            self.assertEqual(score_project(project)["claimed_total"], 100)
            self.assertTrue(score_project(project)["mandatory_ok"])
            project.update(responses={}, evidence={"gnb4-ssp-credit-1": [{"id": "x"}]})
            self.assertEqual(score_project(project)["claimed_total"], 0)
            self.assertFalse(score_project(project)["mandatory_ok"])

    def test_validation(self):
        row = dict(id="gnb4-ssp-credit-1", mandatory=False, max_points=2)
        for bad in [-1, 3, 0.1, True, "2", float("nan")]:
            with self.assertRaises(ValueError):
                validate_claim(row, dict(claimed_points=bad))
        self.assertEqual(validate_claim(row, dict(claimed_points=1, final_points=2)), {"claimed_points": 1})
        with self.assertRaises(ValueError):
            validate_claim(dict(row, mandatory=True), dict(claimed_points=1))

    def test_independent(self):
        pack = commercial_pack()
        pack["categories"].clear()
        self.assertEqual(len(commercial_pack()["categories"]), 6)
        self.assertEqual(COMMERCIAL_TEMPLATE["version"], "4")

    def test_decisions(self):
        from app.services.gnb_v4 import checked_scores, review_result
        row = dict(id="gnb4-ssp-credit-1", mandatory=False, max_points=2)
        tpl = {"categories": [{"criteria": [row]}]}
        for n, status in enumerate(["Rejected", "Partially accepted", "Accepted"]):
            raw = {row["id"]: {"recommended_points": n, "feedback": "Reason"}}
            rec = checked_scores(tpl, raw, "recommended_points")[row["id"]]
            self.assertEqual(review_result(row, {"claimed_points":2}, rec)["status"], status)
        with self.assertRaises(ValueError):
            checked_scores(tpl, {row["id"]: {"final_points": 3}}, "final_points")


class PortableCopyTests(unittest.IsolatedAsyncioTestCase):
    async def test_owner_export(self):
        from app.services.handoff import build_package
        from zipfile import ZipFile
        from unittest.mock import AsyncMock

        project = dict(id="p", status="assigned", team=["private-contact"], evidence={
            "a": [{"filename":"abc.pdf","original_name":"../../name.pdf","stage":"Certification"}]})
        template = {"categories":[{"name":"SSP","criteria":[dict(
            id="a",code="MR 1",name="Plan",mandatory=True,max_points=0)]}]}
        loader = AsyncMock(return_value=(b"test-file", {}))
        with self.assertRaises(ValueError):
            await build_package(project, template, loader)
        loader.assert_not_called()
        project.update(status="certified", official_record={"decision":"certified"})
        with await build_package(project, template, loader) as stream:
            with ZipFile(stream) as archive:
                self.assertEqual(archive.read("section-01/item-01/Certification/001-abc.pdf"), b"test-file")
                self.assertNotIn(b"private-contact", archive.read("assessment.json"))
        loader.return_value = None
        with self.assertRaises(ValueError):
            await build_package(project, template, loader)


class StageTests(unittest.TestCase):
    def test_decision_evidence_follows_awarded_credits(self):
        from app.services.gnb_v4 import missing_evidence
        row = dict(id="c", code="C", mandatory=False, evidence_required=True)
        tpl = {"categories":[{"criteria":[row]}]}
        project = dict(evidence_stage="Certification", responses={"c":{"claimed_points":2}},
                       evidence={"c":[{"stage":"Certification","status":"rejected"}]})
        self.assertEqual(missing_evidence(project, tpl), ["C"])
        for field in ("recommended_points", "final_points"):
            self.assertEqual(missing_evidence(project, tpl, {"c":{field:0}}, field), [])
            self.assertEqual(missing_evidence(project, tpl, {"c":{field:1}}, field), ["C"])
        row["mandatory"] = True
        self.assertEqual(missing_evidence(project, tpl, {}, "final_points"), ["C"])

    def test_stage_rules(self):
        from app.services.gnb_v4 import missing_evidence
        row = dict(id="a",code="A",mandatory=True,evidence_required=True,
                   documents={"Certification":["! Plan","? Receipt"]})
        tpl = {"categories":[{"criteria":[row]}]}
        p = dict(evidence_stage="Certification",evidence={"a":[{"stage":"Precertification"}]})
        self.assertTrue(missing_evidence(p,tpl))
        p["evidence"]["a"].append({"stage":"Certification","document":"! Plan"})
        self.assertEqual(missing_evidence(p,tpl),["A · Receipt"])
        p.update(responses={"a":{"exceptions":{"? Receipt":"Not installed"}}})
        self.assertEqual(missing_evidence(p,tpl),[])


class FileTests(unittest.TestCase):
    def test_advisory_checks(self):
        from app.services.screening import inspect_file
        good = inspect_file("plan.pdf", b"%PDF-1.7\n%%EOF")
        self.assertEqual(good["flags"], [])
        self.assertEqual(good["digest"],inspect_file("plan2.PDF", b"%PDF-1.7\n%%EOF")["digest"])
        self.assertTrue(inspect_file("plan.pdf", b"abc")["flags"])
        self.assertTrue(inspect_file("plan.pdf", b"%PDF-1.7")["flags"])
        self.assertTrue(inspect_file("plan.jpg", b"")["flags"])


class PortfolioTests(unittest.TestCase):
    def test_ist_deadline(self):
        from app.services.portfolio import metrics, local
        p={"status":"certified","assignment":{"assigned_at":"2025-12-30T19:00:00Z","due_date":"2025-12-31"},
           "forwarded_at":"2025-12-31T19:00:00Z","recommended_score":{"claimed_total":71},"final_score":{"claimed_total":69}}
        r=metrics([p,{"status":"deleted"},{"status":"assigned","assignment":{"due_date":"2025-12-30"}}],
                  False,local("2026-01-02T12:00:00Z"))
        self.assertEqual((r["total"],r["median_hours"],r["mean_change"]),(2,24,2))
        self.assertEqual((r["on_time"],r["overdue"],r["dated"]),(0,1,1))
        self.assertEqual(r["months"][-1],{"month":"2026-01","count":1})

    def test_auditor_without_dates(self):
        from app.services.portfolio import metrics, local
        r=metrics([{"status":"completed","assigned_at":"unknown"}],True,local("2026-01-02T12:00:00Z"))
        self.assertEqual(r["completed"],1)
        self.assertIsNone(r["median_hours"])


class PassportTests(unittest.TestCase):
    def test_version_changes_and_visibility(self):
        from app.services.passport import changed_keys,passport
        one={"version":1,"responses":{"x":{"met":True}},"evidence":{"y":[{"id":"old"}]}}
        two={"version":2,"responses":{"x":{"met":True}},"evidence":{"y":[{"id":"new"}]}}
        self.assertEqual(changed_keys(one,two),["y"])
        project={"id":"project","name":"HQ","status":"assigned","snapshots":[one,two],
                 "template_snapshot":{"categories":[],"total_max":100},"team":["hidden"],
                 "authority_award":{"number":"hidden","verified":False}}
        result=passport(project)
        self.assertNotIn("hidden",str(result))
        self.assertIsNone(result["authority"])
        self.assertEqual(result["submissions"][1]["changed"],["y"])


class PathwayTests(unittest.TestCase):
    def test_supported_paths(self):
        criterion={"id":"gnb4-ee-credit-2","mandatory":False,"max_points":10}
        response={"pathway":"prescriptive","claimed_points":4}
        self.assertEqual(validate_claim(criterion,response,"owner"),response)
        with self.assertRaises(ValueError):
            validate_claim(criterion,response,"tenant")
        with self.assertRaises(ValueError):
            validate_claim(criterion,{"pathway":"offsite"},"owner")
