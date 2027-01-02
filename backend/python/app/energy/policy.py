"""Object-level authorization independent from transport and database."""
def audit_filter(audit_id, principal):
    role=principal.get('role'); query={'id':audit_id}
    if role=='admin': return query
    if role=='client' and principal.get('id'): return {**query,'client_id':principal['id']}
    if role=='auditor' and principal.get('id') and principal.get('auditor_status')=='approved': return {**query,'auditor_id':principal['id']}
    raise PermissionError('Audit access denied')
