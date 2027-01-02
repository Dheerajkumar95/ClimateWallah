import React, {useState} from "react";
import {createRoot} from "react-dom/client";
import {Popup} from "./Popup";

export interface Question {
  title: string;
  message?: React.ReactNode;
  /** Label of the confirming button. */
  action: string;
  danger?: boolean;
  /** Ask for a text under this label. Blank text cannot be confirmed. */
  field?: string;
}

function Ask({question: q, answer}: {question: Question; answer: (value: string | null) => void}) {
  const [text, setText] = useState("");
  const ready = !q.field || !!text.trim();
  return <Popup title={q.title} size="small" className="cw-ask" close={() => answer(null)} footer={<>
    <button type="button" className="cw-control cw-control-secondary" onClick={() => answer(null)}>Cancel</button>
    <button type="button" className={`cw-control ${q.danger ? "cw-control-danger" : "cw-control-primary"}`} data-testid="ask-confirm"
      disabled={!ready} onClick={() => answer(text.trim())}>{q.action}</button>
  </>}>
    {q.message && <p>{q.message}</p>}
    {q.field && <label className="cw-ask-field">{q.field}
      <textarea autoFocus className="cw-input" rows={3} maxLength={1000} value={text} onChange={event => setText(event.target.value)}/>
    </label>}
  </Popup>;
}

function open(question: Question): Promise<string | null> {
  return new Promise(resolve => {
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    root.render(<Ask question={question} answer={value => {
      root.unmount();
      host.remove();
      resolve(value);
    }}/>);
  });
}

/** Ask for a yes in the shared popup instead of a browser dialog. */
export const ask = async (question: Omit<Question, "field">) => await open(question) !== null;
/** Ask for a text. Resolves to null when the person cancels. */
export const askText = (question: Question & {field: string}) => open(question);
/** Warn before typed text is lost. */
export const askDiscard = (message: string, action = "Discard changes") => ask({title: "Unsaved changes", message, action, danger: true});
