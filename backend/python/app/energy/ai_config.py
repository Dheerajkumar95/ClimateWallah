"""Admin-managed, encrypted Gemini configuration. Never expose credentials to API callers."""
from uuid import uuid4
import os, re, json, base64, hashlib
from datetime import datetime, timezone
import httpx
from cryptography.fernet import Fernet, InvalidToken
from fastapi import Depends, HTTPException
from pydantic import BaseModel, Field, SecretStr
from database import db
from auth import get_current_admin, admin_write
from fastapi import APIRouter
router=APIRouter(prefix='/api/energy',tags=['Energy AI settings'])

def cipher():
    # Separate key preferred. Stable JWT secret fallback supports existing VPS without extra setup.
    raw=os.environ.get('AI_CONFIG_ENCRYPTION_SECRET') or os.environ['JWT_SECRET']
    return Fernet(base64.urlsafe_b64encode(hashlib.sha256(('climatewallah-ai-v1:'+raw).encode()).digest()))

def seal(value): return cipher().encrypt(value.encode()).decode()
def unseal(value): return cipher().decrypt(value.encode()).decode()

def valid_model(model):
    return bool(re.fullmatch(r'gemini-[A-Za-z0-9._-]{1,100}',model or ''))

async def configuration():
    row=await db.energy_ai_settings.find_one({'_id':'global'}) or {}
    if row.get('enabled') is False: return None,None
    model=row.get('model') or os.getenv('ENERGY_GEMINI_MODEL') or 'gemini-2.5-flash'
    key=unseal(row['encrypted_key']) if row.get('encrypted_key') else os.getenv('GEMINI_API_KEY')
    return (key,model) if key and valid_model(model) else (None,None)

async def public_settings():
    row=await db.energy_ai_settings.find_one({'_id':'global'}) or {}
    try:
        key,model=await configuration()
        error=False
    except InvalidToken:
        key=None; error=True
    return {'provider':'gemini','enabled':row.get('enabled',True),
            'model':row.get('model') or os.getenv('ENERGY_GEMINI_MODEL') or 'gemini-2.5-flash',
            'has_key':bool(row.get('encrypted_key') or os.getenv('GEMINI_API_KEY')),
            'configured':bool(key),'key_source':'admin' if row.get('encrypted_key') else 'environment' if os.getenv('GEMINI_API_KEY') else 'none',
            'credential_error':error,'updated_at':row.get('updated_at')}

class Settings(BaseModel):
    model: str=Field(min_length=8,max_length=110)
    enabled: bool=True
    api_key: SecretStr|None=None
    clear_key: bool=False

@router.get('/admin/ai-settings')
async def get_ai_settings(u=Depends(get_current_admin)):
    return await public_settings()

@router.put('/admin/ai-settings')
async def save_ai_settings(p:Settings,u=Depends(admin_write)):
    if not valid_model(p.model): raise HTTPException(400,'Enter a valid Gemini model ID')
    value=p.api_key.get_secret_value().strip() if p.api_key else ''
    if value and (len(value)<15 or len(value)>512 or any(c.isspace() for c in value)):
        raise HTTPException(400,'Invalid API key format')
    if value and p.clear_key: raise HTTPException(400,'Choose replacement or removal, not both')
    stamp=datetime.now(timezone.utc).isoformat()
    update={'$set':{'model':p.model,'enabled':p.enabled,'updated_at':stamp,'updated_by':u['id']}}
    if value: update['$set']['encrypted_key']=seal(value)
    if p.clear_key: update['$unset']={'encrypted_key':''}
    await db.energy_ai_settings.update_one({'_id':'global'},update,upsert=True)
    await db.energy_events.insert_one({'id':str(uuid4()),'event':'AI configuration updated','actor_id':u['id'],'created_at':stamp})
    return await public_settings()

async def generate_json(prompt,mime=None,raw=None,timeout=90):
    key,model=await configuration()
    if not key: return None
    parts=[{'text':prompt}]
    if raw is not None:
        parts.append({'inline_data':{'mime_type':mime,'data':base64.b64encode(raw).decode()}})
    async with httpx.AsyncClient(timeout=timeout,follow_redirects=False) as client:
        res=await client.post(f'https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent',
            headers={'x-goog-api-key':key},json={'contents':[{'parts':parts}],
            'generationConfig':{'responseMimeType':'application/json','temperature':0}})
        res.raise_for_status()
        data=json.loads(res.json()['candidates'][0]['content']['parts'][0]['text'])
        if not isinstance(data,dict): raise ValueError('Invalid AI response')
        return data

@router.post('/admin/ai-settings/test')
async def test_ai_settings(u=Depends(admin_write)):
    try:
        result=await generate_json('Return only a JSON object with key ok and boolean value true.',timeout=20)
        if result is None: raise HTTPException(409,'Enable AI and save a key first')
        if result.get('ok') is not True: raise ValueError('Unexpected response')
    except HTTPException: raise
    except Exception: raise HTTPException(502,'Gemini connection failed. Check key, model access, quota and billing.') from None
    return {'ok':True,'message':'Gemini connection verified'}
