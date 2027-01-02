// The router needs TextEncoder, which the browser imitation of Jest lacks.
import {TextEncoder} from "util";
globalThis.TextEncoder ??= TextEncoder as typeof globalThis.TextEncoder;
