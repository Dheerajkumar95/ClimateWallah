/** A failed request, a validation detail or a plain message. */
interface Failure {
  isAxiosError?: boolean;
  code?: string;
  msg?: string;
  response?: {status: number; data?: {detail?: unknown; request_id?: string}};
}

const fallback="Something went wrong. Please try again.";

export function apiError(value: unknown): string {
  const response=(value as Failure | null | undefined)?.response;
  if((value as Failure | null | undefined)?.isAxiosError && !response)
    return (value as Failure).code==="ECONNABORTED"?"Request timed out. Refresh before retrying.":"Connection interrupted. Check your network and try again.";
  if(response?.status!>=500) {
    const ref=response!.data?.request_id;
    return "Service unavailable. Try again shortly." + (/^[a-f0-9]{32}$/i.test(ref!)?" Reference "+ref:"");
  }
  if(response?.status===401)return "Your session has expired. Sign in again.";
  if(response?.status===429)return "Too many requests. Wait a moment and try again.";
  const detail=response?.data?.detail??value;
  if(typeof detail==="string")return detail.trim()||fallback;
  if(Array.isArray(detail)){
    const messages=detail.slice(0,5).map(e=>{
      if(typeof e==="string")return e;
      if(typeof e?.msg!=="string")return "";
      const field=Array.isArray(e.loc)?e.loc.slice(1).join(".").replaceAll("_"," "):"";
      return field?field+" — "+e.msg:e.msg;
    }).filter(Boolean);
    return messages.join(" ")||fallback;
  }
  return typeof (detail as Failure | null)?.msg==="string"?(detail as {msg: string}).msg:fallback;
}

export function sessionWrite(path: string){
  return /^\/(professional|access|collaboration|energy|client|reviewer|admin\/portal|team|workspace)(?:\/|\?|$)/.test(path)
    && !/\/(register|apply|login|verify|verify-otp|resend-otp)$/.test(path);
}
