/**
 * Editing needs the Java services. It stays hidden until a build switches it on, so the pages of the FastAPI application do not change.
 */
export const fileEditing = process.env.REACT_APP_FILE_EDITING === "true";

export const canOpenInEditor = (name = "") => /\.(pdf|jpe?g|png|webp)$/i.test(name);
export const isPdf = (name = "") => /\.pdf$/i.test(name);

/** Fractions of the page as the person sees it, from its top left corner. */
export type Point = [number, number];
export type Area = [x: number, y: number, width: number, height: number];
export type InkColor = "red" | "blue" | "green" | "black" | "yellow";

/** One step of the server-side editor. Each step works on the result of the steps before it. */
export type EditStep = {ai?: boolean} & (
  | {action: "rotate"; pages: number[]; angle: 90 | 180 | 270}
  | {action: "delete"; pages: number[]}
  | {action: "move"; page: number; to: number}
  | {action: "insert"; after: number; file: string}
  | {action: "crop"; page: number; box: Area}
  | {action: "hide" | "highlight"; page: number; boxes: Area[]}
  | {action: "mark"; page: number; shape: "rectangle" | "ellipse"; box: Area; color: InkColor}
  | {action: "mark"; page: number; shape: "arrow" | "line"; from: Point; to: Point; color: InkColor}
  | {action: "draw"; page: number; points: Point[]; color: InkColor}
  | {action: "text"; page: number; at: Point; text: string; size: number; color: InkColor}
  | {action: "adjust"; brightness: number; contrast: number; gray: boolean}
  | {action: "resize"; side: number});

/** The file before a change. The first change holds the untouched original. */
export interface FileChange {
  at: string;
  by: string;
  role?: string;
  steps: string[];
  file: {url?: string; filename?: string; original_name?: string};
}
export interface EditedMark {
  changes: FileChange[];
}

export type Tool = "crop" | "hide" | "highlight" | "rectangle" | "ellipse" | "arrow" | "draw" | "text";

const round = (value: number) => Math.round(Math.min(1, Math.max(0, value)) * 10000) / 10000;

/** Turns a finished pointer movement into a step. A movement that is too small gives nothing. */
export function stepFrom(tool: Tool, path: Point[], page: number, options: {color: InkColor; text: string; size: number}): EditStep | null {
  if (!path.length) return null;
  const from: Point = [round(path[0]![0]), round(path[0]![1])];
  const last = path[path.length - 1]!;
  const to: Point = [round(last[0]), round(last[1])];
  const {color} = options;
  if (tool === "text") {
    const text = options.text.trim();
    return text ? {action: "text", page, at: from, text, size: options.size, color} : null;
  }
  if (tool === "arrow") return Math.hypot(to[0] - from[0], to[1] - from[1]) < .02 ? null : {action: "mark", shape: "arrow", page, from, to, color};
  if (tool === "draw") {
    if (path.length < 2) return null;
    // The server takes up to 2000 points.
    const every = Math.ceil(path.length / 1500);
    const points = path.filter((_, i) => i % every === 0 || i === path.length - 1).map(([x, y]): Point => [round(x), round(y)]);
    return {action: "draw", page, points, color};
  }
  const x = Math.min(from[0], to[0]), y = Math.min(from[1], to[1]);
  const box: Area = [x, y, round(Math.abs(to[0] - from[0])), round(Math.abs(to[1] - from[1]))];
  if (box[2] < .005 || box[3] < .005) return null;
  if (tool === "crop") return {action: "crop", page, box};
  if (tool === "hide" || tool === "highlight") return {action: tool, page, boxes: [box]};
  return {action: "mark", shape: tool, page, box, color};
}

/** The page to show after new steps, because removed pages change the numbers. */
export function pageAfter(steps: EditStep[], page: number, pages: number) {
  let total = pages, shown = page;
  for (const step of steps) {
    if (step.action === "delete") {
      const before = step.pages.filter(n => n < shown).length;
      total -= step.pages.length;
      shown = Math.max(1, Math.min(total, shown - before));
    } else if (step.action === "move" && step.page === shown) shown = step.to;
    else if (step.action === "insert") {
      shown = step.after + 1;
      total += 1;
    }
  }
  return shown;
}
