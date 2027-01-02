"""One policy for project membership, scoped assessment and attachments."""
from typing import Literal
from fastapi import HTTPException
from pydantic import BaseModel, ConfigDict, Field
from rating_template import project_view_template

Level = Literal["viewer","contributor","editor","manager","custom"]
BASE = {"project","assessment","documents","read_chat"}
CONTRIBUTE = BASE | {"download","send_chat","upload","replace"}
EDIT = CONTRIBUTE | {"edit","claim","meetings","actions","inspections"}
PRESETS = {"viewer": BASE, "contributor": CONTRIBUTE, "editor": EDIT, "manager": EDIT | {"info"}}
DELEGATED = {"manage_team","submit"}
CUSTOM = PRESETS["manager"]
MEMBER = set(PRESETS) | {"custom"}
CHANNEL = {"Message":"send_chat","Action":"actions","Meeting":"meetings","Inspection":"inspections"}


class Grant(BaseModel):
    model_config = ConfigDict(extra="forbid")
    uid: str = Field(min_length=1,max_length=100)
    level: Level
    permissions: list[str] = Field(default_factory=list,max_length=24)
    sections: dict[str,Literal["view","edit","none"]] | None = None
    manage_team: bool = False
    submit: bool = False
    resend: bool = False

    def policy(self,project):
        rights = set(self.permissions) if self.level=="custom" else PRESETS[self.level].copy()
        rights.add("project")
        if not rights <= CUSTOM:
            raise HTTPException(422,"Unsupported permission.")
        if self.manage_team or self.submit:
            if self.level!="manager":
                raise HTTPException(422,"Only project managers can receive delegated actions.")
            if self.manage_team:
                rights.add("manage_team")
            if self.submit:
                rights.add("submit")
        for child,parent in (("download","documents"),("upload","documents"),("replace","upload"),
                             ("edit","assessment"),("claim","edit"),("send_chat","read_chat"),
                             ("meetings","read_chat"),("actions","read_chat"),("inspections","read_chat")):
            if child in rights and parent not in rights:
                raise HTTPException(422,f"Enable {parent.replace('_',' ')} first.")
        if self.sections is not None:
            names={c["slug"] for c in project_view_template(project).get("categories",[])}
            if set(self.sections)!=names:
                raise HTTPException(422,"Refresh the section list.")
            if (rights & DELEGATED) and any(v!="edit" for v in self.sections.values()):
                raise HTTPException(422,"Delegated actions require full section access.")
        return {"level":self.level,"permissions":sorted(rights),"sections":self.sections}


def rights(m):
    level=m.get("level")
    if level=="custom":
        return set(m.get("permissions",[])) & CUSTOM
    result=PRESETS.get(level,set()).copy()
    if level=="manager":
        result.update(DELEGATED.intersection(m.get("permissions",[])))
    return result


def grant(p,user):
    return next((m for m in p.get("members",[]) if m["id"]==user["id"] and m.get("accepted")
                 and not m.get("blocked")),{})


def allowed(p,user,role,action):
    if role in ("owner","reviewer","admin"):
        return True
    return action in rights(grant(p,user))


def require(p,user,role,action):
    if not allowed(p,user,role,action):
        raise HTTPException(403,"Your project access does not allow this action.")


def scope(m,category):
    values=m.get("sections")
    return "edit" if values is None else values.get(category["slug"],"none")


def permitted_keys(p,user,role,action):
    if not allowed(p,user,role,action):
        return set()
    m=grant(p,user) if role in MEMBER else {}
    modes={"edit"} if action in {"edit","upload","replace","claim"} else {"view","edit"}
    return {r["id"] for c in project_view_template(p).get("categories",[]) if scope(m,c) in modes
            for r in c["criteria"]}


def criterion(p,user,role,action,key,response=None):
    if key not in permitted_keys(p,user,role,action):
        raise HTTPException(403,"This section is outside your access.")
    if response is not None and not allowed(p,user,role,"claim"):
        old=(p.get("responses") or {}).get(key,{})
        if response.get("claimed_points",0)!=old.get("claimed_points",0):
            raise HTTPException(403,"Changing points requires Claim credits access.")
