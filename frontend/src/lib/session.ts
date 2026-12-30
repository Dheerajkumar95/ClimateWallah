import type {AxiosInstance, AxiosRequestConfig} from "axios";
import axios from "axios";

// Only timing hints and sign-in events cross tabs. Credentials stay in cookies.
const eventKey = "cw:session:v1";
type EventType = "login" | "logout";
declare module "axios" {
  interface InternalAxiosRequestConfig {
    sessionVersion?: number;
    sessionAccess?: number;
    sessionRetried?: boolean;
  }
}
let flight: Promise<void> | null;
let transport: AxiosInstance;
let readCsrf: () => string | null;
let foreground = false;
let generation = 0;
let until = 0;
let idle = 0;
let signedIn = false;
let locked = false;
const signal = (name:string,detail?:number) => window.dispatchEvent(new CustomEvent("cw:"+name,{detail}));

function publish(type: EventType | "renewed") {
  try {
    localStorage.setItem(eventKey,JSON.stringify({type,idle,until,at:Date.now()}));
  } catch { /* Cookie authentication still works when browser storage is disabled. */ }
}

function timing(nextIdle:unknown,nextAccess:unknown) {
  idle = Number(nextIdle)*1000 || 0;
  until = Number(nextAccess)*1000 || 0;
  signal("deadline",idle);
}

export function onSessionEvent(listener: (type:EventType)=>void) {
  const receive = (event:StorageEvent) => {
    if (event.key !== eventKey || !event.newValue) return;
    let entry;
    try { entry = JSON.parse(event.newValue); } catch { return; }
    if (!entry || typeof entry !== "object") return;
    if (entry.type === "renewed" && signedIn && !locked) timing(entry.idle/1000,entry.until/1000);
    if (entry.type === "logout" || entry.type === "login") listener(entry.type);
  };
  window.addEventListener("storage",receive);
  return () => window.removeEventListener("storage",receive);
}

export function resetSession(type?:EventType) {
  generation++;
  signedIn = type === "login";
  locked = false;
  flight = null;
  timing(0,0);
  if (type) publish(type);
}

export function sessionDeadline() { return idle; }

function expire() {
  if (!signedIn || locked) return;
  locked = true;
  signal("expired");
}

async function renew(active:boolean, version:number, accessAtStart:number) {
  if (version !== generation) throw new axios.CanceledError();
  if (until > Date.now()+30000 && until !== accessAtStart && !active) return;
  let csrf = readCsrf();
  const recover = async () => (await transport.get<{csrf_token:string}>("/auth/refresh-csrf")).data.csrf_token;
  if (!csrf) csrf = await recover();
  const issue = (token:string) => transport.post<{expires_at:number;access_until:number}>("/auth/refresh",null,{
    params:{active},headers:{"X-CSRF-Token":token},
  });
  let result;
  try { result = await issue(csrf); }
  catch (error) {
    if (!axios.isAxiosError(error) || error.response?.status !== 403 || version !== generation) throw error;
    result = await issue(await recover());
  }
  if (version !== generation) throw new axios.CanceledError();
  timing(result.data.expires_at,result.data.access_until);
  publish("renewed");
}

export function refreshSession(active=false):Promise<void> {
  if (flight) {
    // A user interaction arriving mid-poll must still extend inactivity.
    if (active && !foreground) return flight.then(()=>refreshSession(true));
    return flight;
  }
  foreground = active;
  const version = generation;
  const access = until;
  const run = () => renew(active,version,access);
  const promise = Promise.resolve(navigator.locks?.request ? navigator.locks.request("cw-session-refresh",run) : run())
    .catch(error => {
      if (version === generation && error.response?.status === 401) expire();
      throw error;
    }).finally(() => {if (flight === promise) flight = null;});
  flight = promise;
  return promise;
}

export function lockSession() { locked = true; }

const authPath = (url="") => /^\/?(?:admin\/)?auth\//.test(url);
export function installSession(api:AxiosInstance,baseURL:string,csrf:()=>string|null) {
  transport = axios.create({baseURL,withCredentials:true,timeout:12000});
  readCsrf = csrf;
  const local = (cfg:AxiosRequestConfig) => new URL(cfg.url || "",baseURL+"/").origin === new URL(baseURL).origin;
  api.interceptors.request.use(async config => {
    if (!local(config)) return config;
    config.sessionVersion = generation;
    const path = config.url;
    if (authPath(path) || !signedIn) return config;
    if (locked) throw new axios.CanceledError("Sign in to continue");
    if (until && until <= Date.now()+30000) await refreshSession();
    if (locked || config.sessionVersion !== generation) throw new axios.CanceledError();
    config.sessionAccess = until;
    return config;
  });
  api.interceptors.response.use(response => {
    const {config,headers} = response;
    if (config.url === "/auth/me" && config.sessionVersion === generation) {
      signedIn = true;
      locked = false;
      timing(headers["x-idle-until"],headers["x-access-until"]);
    }
    return response;
  }, async error => {
    const cfg = error.config;
    if (error.response?.status !== 401 || !cfg || !local(cfg) || cfg.sessionVersion !== generation ||
        (authPath(cfg.url) && !["/auth/me","/auth/csrf","/admin/auth/me"].includes(cfg.url)) ||
        (!signedIn && cfg.url !== "/auth/me") || locked) throw error;
    if (cfg.sessionRetried) {
      if (cfg.url === "/auth/me") expire();
      throw error;
    }
    if (!until || cfg.sessionAccess === until || cfg.url === "/auth/me") await refreshSession();
    if (cfg.sessionVersion !== generation) throw error;
    // No automatic replay of edits, uploads, payments or other writes.
    if (!["get","head"].includes(cfg.method)) throw error;
    return api.request({...cfg,sessionRetried:true});
  });
}
