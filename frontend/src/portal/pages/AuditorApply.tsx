import type { ApiFailure } from "@/lib/api";
import EarningTerms from "@/workspace/EarningTerms";
import ProfessionalHeader from "../components/ProfessionalHeader";
import React,{useState} from 'react';
import {Link,useNavigate} from 'react-router-dom';
import {api,apiError} from '@/lib/api';
import {usePortalAuth} from '../PortalAuthContext';
import {kycOn} from '@/kyc/kyc';
import PersonalFields, {NO_ANSWERS} from '@/kyc/PersonalFields';
import '@/energy/energy.css';
const title=(k: string)=>k.replaceAll('_',' ');
export default function AuditorApply(){
 const [form,setForm]=useState<Record<string, string>>({name:'',email:'',qualification:'',credential:'',specialization:'',city:''}),[otp,setOtp]=useState(''),[password,setPassword]=useState(''),[step,setStep]=useState(false),[personal,setPersonal]=useState(NO_ANSWERS),[busy,setBusy]=useState(false),[error,setError]=useState('');const {setUser}=usePortalAuth();const navigate=useNavigate();
 async function submit(e: React.FormEvent<HTMLFormElement>){e.preventDefault();setBusy(true);setError('');try{if(!step){await api.post('/energy/auditor/apply',{...form,...(kycOn&&personal)});setStep(true);}else{const r=await api.post('/energy/auditor/verify',{email:form.email,otp,password});setUser(r.data);navigate('/auditor/account',{replace:true});}}catch(e){setError(apiError((e as ApiFailure).response?.data?.detail));}finally{setBusy(false);}}
 return <main className="cw-auth-page min-h-screen bg-[var(--cw-canvas)] px-4 py-10"><div className="cw-energy mx-auto w-full max-w-3xl"><ProfessionalHeader role="Auditor" step={step?1:0}/><form className="cw-card cw-auth-card p-6 md:p-8" onSubmit={submit}>
        <EarningTerms/>{error&&<p role="alert" className="cw-error">{error}</p>}{step?<><p>Verification code sent to {form.email}.</p><label>Six-digit verification code<input required pattern="[0-9]{6}" inputMode="numeric" value={otp} onChange={e=>setOtp(e.target.value)}/></label><label>Choose a password (12+ characters, uppercase, lowercase, number)<input required type="password" minLength={12} maxLength={72} value={password} onChange={e=>setPassword(e.target.value)}/></label></>:<div className="cw-fields">{Object.keys(form).map(k=><label key={k}>{title(k)}<input required type={k==='email'?'email':'text'} value={form[k]} onChange={e=>setForm({...form,[k]:e.target.value})}/></label>)}</div>}{!step&&kycOn&&<PersonalFields phone value={personal} change={setPersonal}/>}<div className="cw-actions"><button disabled={busy} className="cw-primary">{step?'Verify & create application':'Send verification code'}</button>{step&&<button type="button" onClick={()=>setStep(false)}>Change details / request new code</button>}<Link to="/portal/login">Back to sign in</Link></div></form></div></main>;
}
