import type {AuditRights, AuditRole} from '@/types/energy';
export const billsSection = '11_Energy_Bills';
export const documentsSection = '12_Document_Checklist';

export function canEdit(audit: AuditRights, role: AuditRole, section?: string) {
  if (role === 'auditor') {
    return !!audit.auditor_edit && ((audit.status==='draft' && !!audit.draft_authorized) || ['assigned','under_review','changes_requested'].includes(audit.status));
  }
  return role === 'client' && (!audit.shared_access || audit.shared_access[section!] === 'edit');
}
