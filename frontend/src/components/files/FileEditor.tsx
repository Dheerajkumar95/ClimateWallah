import React, {useEffect, useRef, useState} from "react";
import {ask as question, askDiscard} from "@/theme/ask";
import {createPortal} from "react-dom";
import {
  ArrowUpRight, Circle, Crop, EyeOff, FilePlus2, Highlighter, MoveVertical, Pencil, RotateCcw, RotateCw, Sparkles, Square,
  StickyNote, Sun, Trash2, Undo2, X, type LucideIcon,
} from "lucide-react";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Checkbox, Notices} from "@/theme/Controls";
import {isPdf, pageAfter, stepFrom, type EditedMark, type EditStep, type InkColor, type Point, type Tool} from "./editing";
import "./files.css";

interface View {pages: number; image: string; changes: string[]; size: number}
interface Plan {steps: EditStep[]; note: string}
export interface EditorFile {id: string; name: string; edited?: EditedMark}
interface EditorProps<Saved> {
  /** Address of the file in the API, without a slash at the end. */
  base: string;
  file: EditorFile;
  /** Files whose pages can be added to a PDF. */
  others?: EditorFile[];
  close: () => void;
  onSaved: (saved: Saved) => void;
}

const TOOLS: {tool: Tool; label: string; Icon: LucideIcon; help: string}[] = [
  {tool: "crop", label: "Crop", Icon: Crop, help: "Drag over the part that you want to keep."},
  {tool: "hide", label: "Hide", Icon: EyeOff, help: "Drag over private details. The new version no longer contains them. The original does."},
  {tool: "highlight", label: "Highlight", Icon: Highlighter, help: "Drag over the text that you want to highlight."},
  {tool: "text", label: "Note", Icon: StickyNote, help: "Write your note, then click the place where it belongs."},
  {tool: "rectangle", label: "Box", Icon: Square, help: "Drag to draw a box."},
  {tool: "ellipse", label: "Circle", Icon: Circle, help: "Drag to draw a circle."},
  {tool: "arrow", label: "Arrow", Icon: ArrowUpRight, help: "Drag from the start to the tip of the arrow."},
  {tool: "draw", label: "Pen", Icon: Pencil, help: "Draw with the mouse or your finger."},
];
const COLORS: InkColor[] = ["red", "blue", "green", "black"];
const SIZES = [{label: "Small", value: .014}, {label: "Medium", value: .022}, {label: "Large", value: .036}];
const reason = (error: unknown, fallback: string) => apiError(error) || fallback;

export default function FileEditor<Saved>({base, file, others = [], close, onSaved}: EditorProps<Saved>) {
  const dialog = useRef<HTMLDialogElement>(null);
  const pdf = isPdf(file.name);
  const [steps, setSteps] = useState<EditStep[]>([]);
  const [page, setPage] = useState(1);
  const [view, setView] = useState<View | null>(null);
  // The last state that the server could show. A refused step returns to it.
  const good = useRef<{steps: EditStep[]; page: number}>({steps: [], page: 1});
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [tool, setTool] = useState<Tool | "light" | null>(null);
  const [color, setColor] = useState<InkColor>("red");
  const [text, setText] = useState("");
  const [size, setSize] = useState(SIZES[1]!.value);
  const [path, setPath] = useState<Point[]>([]);
  const [light, setLight] = useState({brightness: 0, contrast: 0, gray: false});
  const [request, setRequest] = useState("");
  const [consent, setConsent] = useState(false);
  const [answer, setAnswer] = useState("");
  const disabled = loading || !!busy;

  useEffect(() => {
    const node = dialog.current!;
    node.showModal();
    return () => node.close();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    api.post<View>(base + "/edit/preview", {steps, page}, {signal: controller.signal}).then(({data}) => {
      good.current = {steps, page};
      setView(data);
      setLoading(false);
    }).catch(failure => {
      if (controller.signal.aborted) return;
      setError(reason(failure, "The preview is not available. Try again."));
      setLoading(false);
      if (good.current.steps !== steps || good.current.page !== page) {
        setSteps(good.current.steps);
        setPage(good.current.page);
      }
    });
    return () => controller.abort();
  }, [base, steps, page]);

  const add = (...added: EditStep[]) => {
    setError(""); setAnswer("");
    setPage(pageAfter(added, page, view?.pages || 1));
    setSteps([...steps, ...added]);
  };
  const undo = () => {
    const rest = steps.slice(0, -1), last = steps[steps.length - 1];
    setError(""); setAnswer("");
    if (last?.action === "insert" || last?.action === "move") setPage(1);
    setSteps(rest);
  };
  const leave = async () => {
    if (!busy && (!steps.length || await askDiscard("Close without saving your changes?"))) close();
  };

  const position = (event: React.PointerEvent): Point => {
    const area = event.currentTarget.getBoundingClientRect();
    return [Math.min(1, Math.max(0, (event.clientX - area.left) / area.width)), Math.min(1, Math.max(0, (event.clientY - area.top) / area.height))];
  };
  const drawing = tool && tool !== "light" ? tool : null;
  const finish = () => {
    if (!path.length || !drawing) return;
    const step = stepFrom(drawing, path, page, {color, text, size});
    setPath([]);
    if (step) add(step);
    else if (drawing === "text") setError("Write your note first.");
  };

  async function ask(event: React.FormEvent) {
    event.preventDefault();
    if (disabled || !consent || request.trim().length < 3) return;
    setBusy("ask"); setError(""); setAnswer("");
    try {
      const {data} = await api.post<Plan>(base + "/edit/plan", {steps, page, instruction: request.trim(), consent: true});
      if (data.steps.length) add(...data.steps);
      setAnswer(data.note || (data.steps.length ? "Check the result before you save." : "No change was suggested."));
    } catch (failure) { setError(reason(failure, "AI help is not available now. You can edit with the tools.")); }
    finally { setBusy(""); }
  }
  async function send(url: string, body: object, done: string) {
    setBusy("save"); setError("");
    try {
      const {data} = await api.post<Saved>(base + url, body);
      toast.success(done);
      onSaved(data);
      close();
    } catch (failure) {
      setError(reason(failure, "The file could not be saved. Try again."));
      setBusy("");
    }
  }

  const from = path[0], to = path[path.length - 1];
  const help = tool === "light" ? "Move the sliders, then apply." : TOOLS.find(t => t.tool === tool)?.help;
  const button = (label: string, Icon: LucideIcon, onClick: () => void, pressed?: boolean, off = false) =>
    <button key={label} type="button" aria-pressed={pressed} disabled={disabled || off} onClick={onClick}><Icon size={17} aria-hidden="true"/>{label}</button>;

  return createPortal(<dialog ref={dialog} className="fe-editor" aria-label={"Edit " + file.name}
    onCancel={event => {event.preventDefault(); event.stopPropagation(); leave();}}>
    <Notices/>
    <header>
      <div><h2>Edit {file.name}</h2>
        <p>Your changes are saved as a new version. The original stays stored, and the reviewer can open it.</p></div>
      <button type="button" className="fe-close" aria-label="Close editor" disabled={!!busy} onClick={leave}><X size={19}/></button>
    </header>
    <div className="fe-tools" role="toolbar" aria-label="Editing tools">
      {button("Left", RotateCcw, () => add({action: "rotate", pages: [page], angle: 270}))}
      {button("Right", RotateCw, () => add({action: "rotate", pages: [page], angle: 90}))}
      {TOOLS.map(({tool: name, label, Icon}) => button(label, Icon, () => setTool(tool === name ? null : name), tool === name))}
      {!pdf && button("Light", Sun, () => setTool(tool === "light" ? null : "light"), tool === "light")}
      {pdf && button("Remove page", Trash2, () => add({action: "delete", pages: [page]}), undefined, (view?.pages || 1) < 2)}
    </div>
    <div className="fe-main">
      <section className="fe-stage" aria-label="Page">
        {help && <div className="fe-options">
          <p>{help}</p>
          {drawing === "text" && <>
            <textarea aria-label="Note" rows={2} maxLength={500} value={text} placeholder="Your note" onChange={e => setText(e.target.value)}/>
            <select aria-label="Size of the note" value={size} onChange={e => setSize(Number(e.target.value))}>
              {SIZES.map(s => <option key={s.label} value={s.value}>{s.label}</option>)}</select>
          </>}
          {drawing && !["crop", "hide", "highlight"].includes(drawing) && <select aria-label="Color" value={color} onChange={e => setColor(e.target.value as InkColor)}>
            {COLORS.map(c => <option key={c} value={c}>{c[0]!.toUpperCase() + c.slice(1)}</option>)}</select>}
          {tool === "light" && <>
            {(["brightness", "contrast"] as const).map(key => <label key={key}>{key === "brightness" ? "Brightness" : "Contrast"} {light[key]}
              <input type="range" min={-100} max={100} step={5} value={light[key]} onChange={e => setLight({...light, [key]: Number(e.target.value)})}/></label>)}
            <label className="fe-check"><Checkbox checked={light.gray} onChange={e => setLight({...light, gray: e.target.checked})}/> Black and white</label>
            <button type="button" disabled={disabled || !(light.brightness || light.contrast || light.gray)}
              onClick={() => {add({action: "adjust", ...light}); setLight({brightness: 0, contrast: 0, gray: false});}}>Apply</button>
          </>}
        </div>}
        {view && view.pages > 1 && <div className="fe-pages">
          <button type="button" disabled={disabled || page <= 1} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {page} of {view.pages}</span>
          <button type="button" disabled={disabled || page >= view.pages} onClick={() => setPage(page + 1)}>Next</button>
        </div>}
        {view ? <div className="fe-page" data-busy={loading || undefined} data-tool={drawing || undefined}
          onPointerDown={event => {
            if (!drawing || disabled || event.button) return;
            event.currentTarget.setPointerCapture(event.pointerId);
            setPath([position(event)]);
          }}
          onPointerMove={event => {
            if (!path.length) return;
            const next = position(event);
            setPath(drawing === "draw" ? [...path, next] : [path[0]!, next]);
          }}
          onPointerUp={finish} onPointerCancel={() => setPath([])}>
          <img src={"data:image/png;base64," + view.image} alt={`Page ${page} with your changes`} draggable={false}/>
          {from && to && drawing !== "text" && <svg viewBox="0 0 1 1" preserveAspectRatio="none" aria-hidden="true">
            {drawing === "draw" ? <polyline points={path.map(p => p.join(",")).join(" ")}/> :
              drawing === "arrow" ? <line x1={from[0]} y1={from[1]} x2={to[0]} y2={to[1]}/> :
                <rect x={Math.min(from[0], to[0])} y={Math.min(from[1], to[1])} width={Math.abs(from[0] - to[0])} height={Math.abs(from[1] - to[1])}/>}
          </svg>}
        </div> : loading && <p role="status">Opening the file…</p>}
      </section>
      <aside>
        {error && <p className="fe-error" role="alert">{error}</p>}
        <form onSubmit={ask}>
          <h3><Sparkles size={16} aria-hidden="true"/> Ask AI to edit</h3>
          <textarea aria-label="Describe the change" rows={3} maxLength={1000} value={request} disabled={!!busy} onChange={e => setRequest(e.target.value)}
            placeholder={pdf ? "For example: phone number hide karo, page 2 hatao" : "For example: photo seedha karo aur thoda bright karo"}/>
          <label className="fe-check"><Checkbox checked={consent} disabled={!!busy} onChange={e => setConsent(e.target.checked)}/> Send this file to Google Gemini for my request</label>
          <button type="submit" disabled={disabled || !consent || request.trim().length < 3}>{busy === "ask" ? "Reading the file…" : "Suggest changes"}</button>
          {answer && <p role="status">{answer}</p>}
        </form>
        {pdf && view && view.pages > 1 && <label>Move this page to place
          <select value={page} disabled={disabled} onChange={e => add({action: "move", page, to: Number(e.target.value)})}>
            {Array.from({length: view.pages}, (_, i) => <option key={i} value={i + 1}>{i + 1}</option>)}</select></label>}
        {pdf && others.length > 0 && <label><span><FilePlus2 size={15} aria-hidden="true"/> Add pages after this page from</span>
          <select value="" disabled={disabled} onChange={e => add({action: "insert", after: page, file: e.target.value})}>
            <option value="">Choose a file</option>{others.map(o => <option key={o.id} value={o.id}>{o.name}</option>)}</select></label>}
        {!pdf && <label><span><MoveVertical size={15} aria-hidden="true"/> Reduce the size</span>
          <select value="" disabled={disabled} onChange={e => add({action: "resize", side: Number(e.target.value)})}>
            <option value="">Keep the size</option>{[2400, 1600, 1200, 800].map(n => <option key={n} value={n}>Longest side {n} pixels</option>)}</select></label>}
        <section aria-label="Changes">
          <h3>Changes{view && !!steps.length && <small> · {Math.max(1, Math.round(view.size / 1024)).toLocaleString()} KB</small>}</h3>
          {steps.length ? <ol>{view?.changes.map((change, i) => <li key={i}>{change}</li>)}</ol> : <p>No changes yet.</p>}
          {!!steps.length && button("Undo last change", Undo2, undo)}
          {!!file.edited?.changes.length && !steps.length && <button type="button" disabled={disabled}
            onClick={async () => {if (await question({title: "Go back to the original file?", message: "The edited version will be replaced.", action: "Restore the original", danger: true})) send("/edit/restore", {}, "Original restored");}}>Restore the original</button>}
        </section>
      </aside>
    </div>
    <footer>
      <button type="button" disabled={!!busy} onClick={leave}>Cancel</button>
      <button type="button" className="fe-save" disabled={disabled || !steps.length} onClick={() => send("/edit", {steps}, "Edited version saved")}>
        {busy === "save" ? "Saving…" : "Save as new version"}</button>
    </footer>
  </dialog>, document.body);
}
