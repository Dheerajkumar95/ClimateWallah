import type {SignedInSession} from "@/lib/principal";
interface WorkspaceNotice {id: string; read?: boolean; title: string; message?: string; created_at: string; href?: string; link?: string}
import type { ApiFailure } from "@/lib/api";
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { Bell, CheckCheck, ChevronRight, ExternalLink, LogOut, RefreshCw, UserRound, X } from 'lucide-react';
import { api, apiError, BACKEND } from '@/lib/api';
import { useSession } from '@/context/AuthContext';
import './profile.css';

export const profilePath = (role?: string) => `${role === 'client' ? '/portal' : role === 'admin' ? '/admin' : role === 'auditor' ? '/auditor' : '/reviewer'}/profile`;
export const avatarSource = (url?: string | null) => url?.startsWith('/api/workspace/profile/avatar') ? `${BACKEND}${url}` : '';
export const initials = (name?: string) => (name || 'Account').trim().split(/\s+/).slice(0, 2).map((part) => part[0]).join('').toUpperCase();

export function ProfileAvatar({ profile, className = '' }: {profile?: {name?: string; avatar_url?: string | null} | null; className?: string}) {
  const source = avatarSource(profile?.avatar_url);
  const [failed, setFailed] = useState(false);
  useEffect(() => setFailed(false), [source]);
  return <span className={`cw-avatar ${className}`} aria-hidden="true">{source && !failed ? <img src={source} alt="" onError={() => setFailed(true)} /> : initials(profile?.name)}</span>;
}

function noticeDate(value: string) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '' : date.toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });
}

export default function WorkspaceActions({ role }: {role: string}) {
  const { user, logout } = useSession() as SignedInSession;
  const [profile, setProfile] = useState<{name?: string; email?: string; avatar_url?: string} | null>(null);
  const [notices, setNotices] = useState<WorkspaceNotice[]>([]);
  const [unread, setUnread] = useState(0);
  const [panel, setPanel] = useState<'notifications' | 'profile' | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [loggingOut, setLoggingOut] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const bellButton = useRef<HTMLButtonElement>(null);
  const profileButton = useRef<HTMLButtonElement>(null);
  const mounted = useRef(false);
  const noticeRevision = useRef(0);
  const location = useLocation();
  const navigate = useNavigate();

  const refresh = useCallback(async () => {
    const ticket = ++noticeRevision.current;
    try {
      const { data } = await api.get('/workspace/notifications');
      if (!mounted.current || ticket !== noticeRevision.current) return;
      setNotices(data.items || []); setUnread(data.unread_count || 0); setError(''); setLoaded(true);
    } catch (e) {
      if (mounted.current && ticket === noticeRevision.current) { setError('Notifications could not be refreshed.'); setLoaded(true); }
    }
  }, []);

  useEffect(() => {
    mounted.current = true;
    let active = true;
    const loadProfile = () => api.get('/workspace/profile').then(({ data }) => { if (active) setProfile(data); }).catch(() => {});
    loadProfile(); refresh();
    const timer = setInterval(() => { if (document.visibilityState === 'visible') refresh(); }, 30000);
    const onVisibility = () => { if (document.visibilityState === 'visible') refresh(); };
    window.addEventListener('cw-profile-updated', loadProfile);
    document.addEventListener('visibilitychange', onVisibility);
    return () => { active = false; mounted.current = false; noticeRevision.current += 1; clearInterval(timer); window.removeEventListener('cw-profile-updated', loadProfile); document.removeEventListener('visibilitychange', onVisibility); };
  }, [refresh, user?.id]);

  useEffect(() => setPanel(null), [location.pathname, location.search]);
  useEffect(() => {
    if (!panel) return undefined;
    const closeOutside = (event: MouseEvent) => { if (!root.current?.contains(event.target as Node)) setPanel(null); };
    const escape = (event: KeyboardEvent) => { if (event.key === 'Escape') { setPanel(null); (panel === 'notifications' ? bellButton : profileButton).current?.focus(); } };
    document.addEventListener('pointerdown', closeOutside); document.addEventListener('keydown', escape);
    return () => { document.removeEventListener('pointerdown', closeOutside); document.removeEventListener('keydown', escape); };
  }, [panel]);

  const markRead = async (notice: WorkspaceNotice) => {
    if (busy) return;
    setBusy(true);
    try {
      if (!notice.read) {
        noticeRevision.current += 1;
        await api.post(`/workspace/notifications/${encodeURIComponent(notice.id)}/read`);
        setNotices((items) => items.map((item) => item.id === notice.id ? { ...item, read: true } : item));
        setUnread((count) => Math.max(0, count - 1));
      }
      const href = notice.href || notice.link;
      const allowedRoot = role === 'client' ? '/portal/' : role === 'admin' ? '/admin/' : role === 'auditor' ? '/auditor' : '/reviewer/';
      if (typeof href === 'string' && href.startsWith(allowedRoot) && !href.includes('\\')) navigate(href);
      setError('');
    } catch (e) { setError(apiError((e as ApiFailure).response?.data?.detail) || 'Could not mark this notification as read.'); }
    finally { setBusy(false); }
  };

  const markAll = async () => {
    setBusy(true); noticeRevision.current += 1;
    try { await api.post('/workspace/notifications/read-all'); await refresh(); }
    catch (e) { setError('Could not mark notifications as read. Please retry.'); }
    finally { setBusy(false); }
  };

  const signOut = async () => {
    setLoggingOut(true);
    try { await logout(); navigate(role === 'admin' ? '/admin/login' : '/portal/login'); }
    catch (e) { setError('Sign out failed. Please try again.'); }
    finally { setLoggingOut(false); }
  };

  const account = (profile || user) as {name?: string; email?: string; avatar_url?: string} | null;
  return <div className="cw-account-actions" ref={root}>
    <div className="cw-header-identity"><strong>{account?.name || 'My account'}</strong><span>{role === 'admin' ? 'Workspace administrator' : `${role[0].toUpperCase()}${role.slice(1)} workspace`}</span></div>
    <button ref={bellButton} type="button" className={`cw-header-icon ${panel === 'notifications' ? 'is-open' : ''}`} aria-label={`Notifications${unread ? `, ${unread} unread` : ''}`} aria-expanded={panel === 'notifications'} aria-controls="cw-notifications-panel" onClick={() => { setPanel((old) => old === 'notifications' ? null : 'notifications'); refresh(); }}>
      <Bell size={20} strokeWidth={1.7} />{unread > 0 && <span className="cw-unread-dot" data-testid="unread-notification-dot" />}
    </button>
    <button ref={profileButton} type="button" className={`cw-header-icon cw-profile-trigger ${panel === 'profile' ? 'is-open' : ''}`} aria-label="Open profile menu" aria-expanded={panel === 'profile'} aria-controls="cw-profile-menu" onClick={() => setPanel((old) => old === 'profile' ? null : 'profile')}><ProfileAvatar profile={account} /></button>

    {panel === 'notifications' && <section className="cw-account-popover cw-notifications-popover" id="cw-notifications-panel" aria-label="Notifications">
      <div className="cw-popover-heading"><div><h2>Notifications</h2><p>{unread ? `${unread} unread update${unread === 1 ? '' : 's'}` : 'You’re all caught up'}</p></div><button className="cw-popover-close" aria-label="Close notifications" onClick={() => { setPanel(null); bellButton.current?.focus(); }}><X size={18} /></button></div>
      <div className="cw-notice-toolbar"><span>Latest activity</span><button onClick={markAll} disabled={!unread || busy}><CheckCheck size={15} /> Mark all read</button></div>
      {error && <div className="cw-notice-error" role="alert">{error}<button onClick={refresh} aria-label="Retry notifications"><RefreshCw size={15} /></button></div>}
      <div className="cw-notification-list" aria-busy={busy || !loaded}>
        {!loaded ? <p className="cw-notice-empty">Loading your updates…</p> : !notices.length ? <div className="cw-notice-empty"><Bell size={26} /><strong>No updates yet</strong><span>Audit, review and project updates will appear here.</span></div> : notices.map((notice) => <button key={notice.id} className={`cw-notification-row ${notice.read ? '' : 'is-unread'}`} onClick={() => markRead(notice)} disabled={busy}>
          <span className="cw-notification-symbol"><Bell size={16} />{!notice.read && <i />}</span><span className="cw-notification-content"><strong>{notice.title}</strong><span>{notice.message}</span><time dateTime={notice.created_at}>{noticeDate(notice.created_at)}</time></span>{(notice.href || notice.link) && <ChevronRight size={15} />}
        </button>)}
      </div>
      <div className="cw-popover-footer">Your activity, in one place</div>
    </section>}

    {panel === 'profile' && <section className="cw-account-popover cw-profile-popover" id="cw-profile-menu" aria-label="Account menu">
      <div className="cw-menu-profile"><ProfileAvatar profile={account} /><div><strong>{account?.name}</strong><span>{account?.email}</span></div></div>
      <nav aria-label="Account"><Link to={profilePath(role)}><UserRound size={17} /><span>My profile<small>Personal details & photo</small></span><ChevronRight size={15} /></Link><Link to="/"><ExternalLink size={17} /><span>Visit website</span></Link><button onClick={signOut} disabled={loggingOut}><LogOut size={17} /><span>{loggingOut ? 'Signing out…' : 'Sign out'}</span></button></nav>
      {error && <p className="cw-notice-error" role="alert">{error}</p>}
    </section>}
  </div>;
}
