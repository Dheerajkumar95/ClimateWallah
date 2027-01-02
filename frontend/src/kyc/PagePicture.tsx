import React, {useEffect, useState} from "react";
import {ExternalLink, FileText} from "lucide-react";
import {api, apiError, API} from "@/lib/api";
import {Popup} from "@/theme/Popup";

/** One page of a PDF or photo as a picture, so nobody has to open the file to read it. */
export default function PagePicture({base, title}: {base: string; title: string}) {
  const [page, pick] = useState(1);
  const [view, show] = useState<{pages: number; image: string} | null>(null);
  const [error, report] = useState("");
  const [large, enlarge] = useState(false);
  useEffect(() => {
    const stop = new AbortController();
    show(null);
    report("");
    api.get(`${base}/picture`, {params: {page}, signal: stop.signal}).then(r => show(r.data))
      .catch(e => {if (!stop.signal.aborted) report(apiError(e));});
    return () => stop.abort();
  }, [base, page]);

  const turn = view && view.pages > 1 && <div className="kyc-turn">
    <button type="button" className="cw-control cw-control-secondary" disabled={page <= 1} onClick={() => pick(page - 1)}>Previous</button>
    <span>Page {page} of {view.pages}</span>
    <button type="button" className="cw-control cw-control-secondary" disabled={page >= view.pages} onClick={() => pick(page + 1)}>Next</button>
  </div>;
  const picture = view && <img src={"data:image/png;base64," + view.image} alt={`${title}, page ${page}`}/>;
  return <div className="kyc-picture">
    {error ? <p role="alert"><FileText size={18}/> {error}</p> : !view ? <p role="status">Preparing the picture…</p>
      : <button type="button" className="kyc-zoom" aria-label={`Enlarge ${title}`} onClick={() => enlarge(true)}>{picture}</button>}
    {turn}
    <a href={`${API}${base}`} target="_blank" rel="noreferrer"><ExternalLink size={15}/> Open the file</a>
    {large && <Popup title={title} size="large" close={() => enlarge(false)}>
      <div className="kyc-large">{picture || <p role="status">Preparing the picture…</p>}{turn}</div>
    </Popup>}
  </div>;
}
