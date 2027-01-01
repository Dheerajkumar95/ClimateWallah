import React, {useEffect, useRef, useState} from "react";
import {Undo2} from "lucide-react";
import {Popup} from "@/theme/Popup";

type Area = {x: number; y: number; width: number; height: number};
const SIDE = 2200;

/**
 * Black boxes over the first 8 digits of an Aadhaar photo. The photo is drawn again in the browser, so the uploaded copy holds
 * only black in these places and no data of the original file.
 */
export default function MaskPhoto({file, close, done}: {file: File; close: () => void; done: (masked: File) => void}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const picture = useRef<ImageBitmap | null>(null);
  const start = useRef<{x: number; y: number} | null>(null);
  const [areas, setAreas] = useState<Area[]>([]);
  const [current, setCurrent] = useState<Area | null>(null);
  const [size, setSize] = useState<{width: number; height: number} | null>(null);
  const [error, setError] = useState("");

  useEffect(() => {
    let gone = false;
    createImageBitmap(file, {imageOrientation: "from-image"}).then(image => {
      if (gone) return;
      const scale = Math.min(1, SIDE / Math.max(image.width, image.height));
      picture.current = image;
      setSize({width: Math.round(image.width * scale), height: Math.round(image.height * scale)});
    }).catch(() => setError("This photo cannot be opened. Choose a JPG, PNG or WEBP photo."));
    return () => {gone = true; picture.current?.close();};
  }, [file]);

  useEffect(() => {
    const ink = canvas.current?.getContext("2d");
    if (!ink || !size || !picture.current) return;
    ink.drawImage(picture.current, 0, 0, size.width, size.height);
    ink.fillStyle = "#000";
    for (const area of current ? [...areas, current] : areas) ink.fillRect(area.x, area.y, area.width, area.height);
  }, [areas, current, size]);

  const point = (e: React.PointerEvent) => {
    const box = canvas.current!.getBoundingClientRect();
    return {x: (e.clientX - box.left) * size!.width / box.width, y: (e.clientY - box.top) * size!.height / box.height};
  };
  function move(e: React.PointerEvent) {
    if (!start.current) return;
    const at = point(e), from = start.current;
    setCurrent({x: Math.min(at.x, from.x), y: Math.min(at.y, from.y), width: Math.abs(at.x - from.x), height: Math.abs(at.y - from.y)});
  }
  function end() {
    if (current && current.width > 4 && current.height > 4) setAreas([...areas, current]);
    start.current = null;
    setCurrent(null);
  }
  function use() {
    canvas.current!.toBlob(blob => {
      if (!blob) return setError("The photo could not be saved. Please try again.");
      done(new File([blob], "aadhaar-masked.jpg", {type: "image/jpeg"}));
    }, "image/jpeg", .9);
  }

  return <Popup title="Hide the first 8 digits" size="large" close={close}
    subtitle="Drag over the first 8 digits of the Aadhaar number. Also hide the QR code. Keep the last 4 digits, the name and the photo visible."
    footer={<>
      <button type="button" className="cw-control cw-control-secondary" disabled={!areas.length} onClick={() => setAreas(areas.slice(0, -1))}><Undo2/> Undo</button>
      <button type="button" className="cw-control cw-control-primary" disabled={!areas.length} onClick={use}>Use this photo</button>
    </>}>
    {error && <p role="alert">{error}</p>}
    {size && <canvas ref={canvas} className="kyc-mask" data-testid="mask-photo" width={size.width} height={size.height}
      onPointerDown={e => {e.currentTarget.setPointerCapture(e.pointerId); start.current = point(e);}} onPointerMove={move} onPointerUp={end} onPointerCancel={end}/>}
    <p className="kyc-note">The original photo does not leave your device. You can also download a masked Aadhaar from the UIDAI website and upload that.</p>
  </Popup>;
}
