import type {EvidenceFile, Person, ProjectRecord} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import React, { useState } from "react";
import { Trash2 } from "lucide-react";
import { toast } from "sonner";
import { useNavigate } from "react-router-dom";
import { api, apiError } from "@/lib/api";
import { Popup } from "@/theme/Popup";
import { Btn } from "@/components/panel/ui";
import { EvidenceUploader } from "./EvidenceUploader";
import { inpCls } from "./ui";

type Contact = Omit<Person, "id"> & {role?: string};

export function DeleteDraft({ project }: {project: Pick<ProjectRecord, "id" | "name">}) {
  const [open, setOpen] = useState(false);
  const navigate = useNavigate();
  const [confirmation, setConfirmation] = useState("");
  const [busy, setBusy] = useState(false);
  async function remove() {
    if (busy || confirmation !== "DELETE") return;
    setBusy(true);
    try {
      await api.delete(`/client/projects/${project.id}`, { data: { confirmation } });
      navigate("/portal/projects", { replace: true });
      toast.success("Draft removed");
    } catch (e) {
      toast.error(apiError((e as ApiFailure).response?.data?.detail));
      setBusy(false);
    }
  }
  return <>
    <button type="button" aria-label="Delete draft" title="Delete draft" className="rounded-lg p-2 text-red-700 hover:bg-red-50"
      onClick={() => {setConfirmation("");setOpen(true);}}><Trash2 size={19} /></button>
    {open && <Popup title={`Delete ${project.name}?`} size="small" busy={busy} close={() => setOpen(false)} footer={<>
      <Btn variant="outline" disabled={busy} onClick={() => setOpen(false)}>Cancel</Btn>
      <Btn variant="danger" disabled={busy || confirmation !== "DELETE"} onClick={remove}>Delete</Btn>
    </>}>
      <label className="block text-sm">Type DELETE to remove this draft from your portfolio.
        <input className={inpCls} value={confirmation} onChange={e => setConfirmation(e.target.value)} />
      </label>
    </Popup>}
  </>;
}

export function ProjectTools({ data }: {data: {project: ProjectRecord; media?: EvidenceFile[]; team?: Contact[]}}) {
  const [media, setMedia] = useState<EvidenceFile[]>(data.media || []);
  const [team, setTeam] = useState<Contact[]>(data.team || []);
  const [busy, setBusy] = useState(false);
  const {project} = data;
  const draft = project.status === "draft";
  async function save() {
    setBusy(true);
    try {
      const result = await api.put(`/client/projects/${project.id}/contacts`, team);
      setTeam(result.data);
      toast.success("Contacts saved");
    } catch (e) { toast.error(apiError((e as ApiFailure).response?.data?.detail)); }
    finally {setBusy(false);}
  }
  return <div className="mb-5 grid items-start gap-3 md:grid-cols-2">
    <details className="rounded-xl border bg-white p-4">
      <summary className="cursor-pointer font-medium">Project media ({media.length})</summary>
      <EvidenceUploader projectId={project.id} files={media} editable={draft} onChange={setMedia} />
    </details>
    <details className="rounded-xl border bg-white p-4">
      <summary className="cursor-pointer font-medium">Team contacts ({team.length})</summary>
      <p className="my-3 text-sm">Contacts do not receive login access.</p>
      {team.map((member,index) => <fieldset key={index} disabled={!draft || busy} className="mb-3 grid gap-2">
        {(["name","email","role"] as const).map(field => <input key={field} type={field === "email" ? "email" : "text"}
          className={inpCls} aria-label={field + " " + (index+1)} placeholder={field} value={member[field] || ""}
          onChange={e => setTeam(team.map((item,i) => i === index ? {...item,[field]:e.target.value} : item))} />)}
        {draft && <button className="justify-self-end text-sm text-red-700" onClick={() => setTeam(team.filter((_,i) => index !== i))}>Remove</button>}
      </fieldset>)}
      {draft && <div className="flex flex-wrap justify-between gap-3">
        <button disabled={busy} onClick={() => setTeam([...team,{name:"",role:"",email:""}])}>+ Add contact</button>
        <button disabled={busy} onClick={save} className="rounded-lg bg-deep-forest-green p-2 text-white">Save contacts</button>
      </div>}
    </details>
  </div>;
}
