"""The AI worker with a stand-in for the provider. Everything else, from the prompt to the check of the answer, is the real worker."""
import json

from app.energy import ai_config
from app.energy.ai_worker import app  # noqa: F401  uvicorn starts this application

ANSWERS = {
    # One useful step, one note with words that nobody asked for, and one step that does not exist.
    'phone': dict(steps=[dict(action='hide', page=1, boxes=[[185, 60, 215, 420]]), dict(action='text', page=1, at=[500, 100], text='Approved by the engineer'),
                         dict(action='replace_text', page=1, old='1200', new='1800')], note='Phone number hide kar diya.'),
    'area': dict(steps=[], note='File ke numbers badle nahi ja sakte.'),
}


async def generate_json(prompt, mime=None, raw=None, timeout=90):
    request = json.loads(prompt[prompt.rindex(': "') + 2:])
    if mime != 'application/pdf' or not raw.startswith(b'%PDF-'):
        raise ValueError('The file did not reach the provider.')
    return next(answer for word, answer in ANSWERS.items() if word in request)


ai_config.generate_json = generate_json
