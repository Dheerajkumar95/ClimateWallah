import type {SignedInSession} from "@/lib/principal";
type ProfileField = 'name' | 'phone' | 'organization' | 'designation' | 'city' | 'address' | 'bio';
interface Profile {
  role: string; name: string; email: string; phone?: string; organization?: string; designation?: string; city?: string;
  address?: string; bio?: string; avatar_url?: string; created_at?: string; public_id?: string; is_demo?: boolean;
}
import type { ApiFailure } from "@/lib/api";
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { Camera, Check, CheckCircle2, Mail, MapPin, ShieldCheck, Trash2, UserRound } from 'lucide-react';
import { api, apiError } from '@/lib/api';
import { useSession } from '@/context/AuthContext';
import { ProfileAvatar } from './WorkspaceActions';
import './profile.css';

const editableFields: ProfileField[] = ['name', 'phone', 'organization', 'designation', 'city', 'address', 'bio'];
const editable = (value?: Partial<Profile> | null) => Object.fromEntries(editableFields.map((field) => [field, value?.[field] || '']));
const labelRole = (role?: string) => role === 'admin' ? 'Administrator' : `${(role || 'Account')[0].toUpperCase()}${(role || 'Account').slice(1)}`;

export default function ProfilePage() {
  const { user, setUser } = useSession() as SignedInSession;
  const [profile, setProfile] = useState<Profile | null>(null);
  const [form, setForm] = useState(editable());
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [photoBusy, setPhotoBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const inputRef = useRef<HTMLInputElement>(null);
  const load = useCallback(async () => {
    setLoading(true); setError('');
    try { const { data } = await api.get('/workspace/profile'); setProfile(data); setForm(editable(data)); }
    catch (e) { setError('Your profile could not be loaded. Please try again.'); }
    finally { setLoading(false); }
  }, []);
  useEffect(() => { load(); }, [load]);

  const reflectProfile = (data: Profile) => {
    setProfile(data);
    if (user) setUser({ ...user, name: data.name, phone: data.phone, organization: data.organization, avatar_url: data.avatar_url });
    window.dispatchEvent(new Event('cw-profile-updated'));
  };
  const save = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault(); setSaving(true); setError(''); setNotice('');
    try { const { data } = await api.put('/workspace/profile', form); reflectProfile(data); setForm(editable(data)); setNotice('Profile details saved.'); }
    catch (e) { setError(apiError((e as ApiFailure).response?.data?.detail) || 'Your changes could not be saved.'); }
    finally { setSaving(false); }
  };
  const changePhoto = async (file?: File) => {
    if (!file) return;
    setError(''); setNotice('');
    if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) { setError('Choose a JPG, PNG or WebP image.'); return; }
    if (file.size > 2 * 1024 * 1024) { setError('Choose a profile photo smaller than 2 MB.'); return; }
    setPhotoBusy(true);
    try { const body = new FormData(); body.append('file', file); const { data } = await api.post('/workspace/profile/avatar', body); reflectProfile(data); setNotice('Profile photo updated.'); }
    catch (e) { setError(apiError((e as ApiFailure).response?.data?.detail) || 'The profile photo could not be uploaded.'); }
    finally { setPhotoBusy(false); if (inputRef.current) inputRef.current.value = ''; }
  };
  const removePhoto = async () => {
    setPhotoBusy(true); setError(''); setNotice('');
    try { const { data } = await api.delete('/workspace/profile/avatar'); reflectProfile(data); setNotice('Profile photo removed.'); }
    catch (e) { setError('The profile photo could not be removed.'); }
    finally { setPhotoBusy(false); }
  };
  const changed = JSON.stringify(form) !== JSON.stringify(editable(profile));
  const role = profile?.role || user?.role;
  const fieldsCompleted = editableFields.filter((field) => (profile?.[field] || '').trim()).length;
  const joined = profile?.created_at && !Number.isNaN(new Date(profile.created_at).getTime()) ? new Date(profile.created_at).toLocaleDateString('en-IN', { month: 'long', year: 'numeric' }) : null;

  if (loading) return <div className="cw-profile-page" aria-busy="true"><div className="cw-profile-heading"><span className="cw-profile-eyebrow">ACCOUNT</span><h1>My profile</h1><p>Loading your account details…</p></div><div className="cw-profile-skeleton" /><div className="cw-profile-skeleton short" /></div>;
  if (!profile) return <div className="cw-profile-load-error" role="alert"><UserRound size={32} /><h1>Let’s get your profile</h1><p>{error}</p><button className="cw-profile-primary" onClick={load}>Try again</button></div>;

  return <div className="cw-profile-page">
    <div className="cw-profile-heading"><span className="cw-profile-eyebrow">YOUR ACCOUNT</span><h1>My profile</h1><p>The details behind your work. Keep your team and project contacts up to date.</p></div>
    {error && <div className="cw-profile-alert error" role="alert">{error}</div>}
    {notice && <div className="cw-profile-alert success" role="status"><CheckCircle2 size={18} />{notice}</div>}
    <div className="cw-profile-grid">
      <aside className="cw-profile-summary">
        <div className="cw-profile-cover"><span>CLIMATEWALLAH</span><ShieldCheck size={21} /></div>
        <div className="cw-profile-summary-content">
          <div className="cw-profile-photo-wrap"><ProfileAvatar profile={profile} className="cw-profile-photo" /><button type="button" aria-label="Change profile photo" className="cw-photo-button" onClick={() => inputRef.current?.click()} disabled={photoBusy}><Camera size={17} /></button></div>
          <span className="cw-profile-role">{labelRole(role)}</span><h2>{profile.name}</h2><p>{profile.designation || 'ClimateWallah workspace member'}</p>{profile.organization && <strong className="cw-profile-company">{profile.organization}</strong>}
          <div className="cw-photo-controls"><button type="button" onClick={() => inputRef.current?.click()} disabled={photoBusy}>{photoBusy ? 'Updating photo…' : 'Upload photo'}</button>{profile.avatar_url && <button type="button" className="cw-photo-remove" onClick={removePhoto} disabled={photoBusy} aria-label="Remove profile photo"><Trash2 size={16} /></button>}</div>
          <input className="cw-visually-hidden" type="file" ref={inputRef} aria-label="Profile photo" accept="image/jpeg,image/png,image/webp" onChange={(event) => changePhoto(event.target.files![0])} />
          <small className="cw-photo-help">JPG, PNG or WebP · up to 2 MB</small>
          <div className="cw-profile-contact"><div><Mail size={16} /><span>{profile.email}</span></div>{profile.city && <div><MapPin size={16} /><span>{profile.city}</span></div>}</div>
          <dl className="cw-profile-facts"><div><dt>Account ID</dt><dd>{profile.public_id || 'Administrator'}</dd></div><div><dt>Member since</dt><dd>{joined || 'Not recorded'}</dd></div></dl>
          <div className="cw-profile-completeness"><div><strong>Profile details</strong><span>{fieldsCompleted}/{editableFields.length}</span></div><progress value={fieldsCompleted} max={editableFields.length} aria-label="Profile fields completed" /><p>A complete profile helps collaborators know who they’re working with.</p></div>
        </div>
      </aside>
      <div className="cw-profile-editor">
        <form className="cw-profile-form" onSubmit={save}>
          <header><span className="cw-profile-section-icon"><UserRound size={20} /></span><div><h2>Personal & professional details</h2><p>Your account information, in one place.</p></div></header>
          <div className="cw-profile-fields">
            <label><span>Full name <span className="cw-profile-required" aria-hidden="true">*</span></span><input name="name" required minLength={2} maxLength={150} autoComplete="name" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} /></label>
            <label>Phone number<input name="phone" type="tel" maxLength={30} autoComplete="tel" placeholder="Add your contact number" value={form.phone} onChange={(e) => setForm({ ...form, phone: e.target.value })} /></label>
            <label>Email address<input name="email" type="email" value={profile.email} readOnly aria-describedby="profile-email-help" /><small id="profile-email-help">Your sign-in email. Contact your administrator to change it.</small></label>
            <label>Role<input value={labelRole(role)} readOnly aria-label="Account role" /><small>Your access is managed by your administrator.</small></label>
            <label>Organization<input name="organization" maxLength={180} autoComplete="organization" placeholder="Company or practice name" value={form.organization} onChange={(e) => setForm({ ...form, organization: e.target.value })} /></label>
            <label>Designation<input name="designation" maxLength={120} autoComplete="organization-title" placeholder="Your professional title" value={form.designation} onChange={(e) => setForm({ ...form, designation: e.target.value })} /></label>
            <label>City<input name="city" maxLength={100} autoComplete="address-level2" placeholder="City" value={form.city} onChange={(e) => setForm({ ...form, city: e.target.value })} /></label>
            <label>Address<input name="address" maxLength={500} autoComplete="street-address" placeholder="Office or correspondence address" value={form.address} onChange={(e) => setForm({ ...form, address: e.target.value })} /></label>
            <label className="cw-field-full">About you<textarea name="bio" rows={4} maxLength={1000} placeholder="A little about your role, experience and work." value={form.bio} onChange={(e) => setForm({ ...form, bio: e.target.value })} /><small>{form.bio.length}/1,000 characters</small></label>
          </div>
          <footer><p>{changed ? 'You have unsaved changes.' : 'Your profile is up to date.'}</p><div><button type="button" className="cw-profile-secondary" disabled={!changed || saving} onClick={() => setForm(editable(profile))}>Reset changes</button><button type="submit" className="cw-profile-primary" disabled={saving || photoBusy || !changed}><Check size={17} />{saving ? 'Saving…' : 'Save changes'}</button></div></footer>
        </form>
        <section className="cw-profile-security"><span className="cw-profile-section-icon"><ShieldCheck size={21} /></span><div><h2>Account security</h2><p>{profile.is_demo ? 'Your administrator manages the sign-in credentials for this presentation account.' : role === 'admin' ? 'Update your password from the administrator security settings.' : 'Use your registered email to securely reset your password.'}</p></div>{!profile.is_demo && <Link to={role === 'admin' ? '/admin/change-password' : '/portal/forgot-password'}>{role === 'admin' ? 'Change password' : 'Reset password'}</Link>}</section>
      </div>
    </div>
  </div>;
}
