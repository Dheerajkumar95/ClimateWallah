"""The submission stage of a certification project: pre-certification, certification or both. Only the Java side plays, FastAPI knows one stage."""
import sys

from editing import check, run
from pair import PHONE
from scenarios import pdf

NAMES = {'Precertification': 'Pre-certification', 'Certification': 'Certification'}
WIDE = dict(width=1366, height=900)


def create(w, name, stages):
    page = w.go('client', '/portal/projects/new/IGBC')
    page.get_by_test_id('cp-name').fill(name)
    order = page.evaluate("""() => ['cp-name', 'cp-stages'].map(id => document.querySelector(`[data-testid=${id}]`).getBoundingClientRect().top)""")
    check(order[0] < order[1], 'The project name has to come before the submission stage.')
    for stage in NAMES:
        page.get_by_test_id('cp-stage-' + stage).set_checked(False)
    page.get_by_test_id('cp-next').click()
    page.get_by_text('Select at least one submission stage.').first.wait_for()
    for stage in stages:
        page.get_by_test_id('cp-stage-' + stage).set_checked(True)
    w.step(name + ' - form', 'client')
    page.get_by_test_id('cp-next').click()
    page.get_by_test_id('cp-area').fill('1800')
    page.get_by_test_id('cp-next').click()
    page.get_by_test_id('cp-city').fill('Pune')
    page.get_by_test_id('cp-submit').click()
    page.wait_for_url(lambda url: '/projects/new' not in url)
    w.settle('client')
    w.vars['project'] = page.url.split('/projects/')[1].split('/')[0].split('?')[0]
    w.step(name + ' - overview', 'client')
    return page


def opened(w, page, address, key):
    w.go('client', address)
    row = page.get_by_test_id('criterion-' + key)
    row.locator('summary').first.click()
    row.locator('details.cw-evidence summary', has_text='Supporting evidence').first.click()
    return row


def shown(page, key):
    return [stage for stage in NAMES if page.get_by_test_id(f'stage-{stage}-{key}').count()]


def assessment(w):
    return w.pages['client'].evaluate("""async id => (await (await fetch(`/api/client/projects/${id}/assessment`, {credentials: 'include'})).json())""", w.vars['project'])


def journey(w):
    w.pair.borrowed = False
    page = w.enter('client')
    for stages in (['Precertification'], ['Certification'], ['Precertification', 'Certification']):
        title = ' and '.join(NAMES[s] for s in stages) + ' Tower'
        create(w, title, stages)
        check(assessment(w)['evidence_stages'] == stages, 'The project has other stages than chosen.')
        w.tap('client', 'overview-continue-btn')
        address = page.url[page.url.index('/portal/'):]
        keys = page.locator('details.cw-requirement').evaluate_all('rows => rows.map(r => r.dataset.testid.slice(10))')
        key = keys[0]
        row = opened(w, page, address, key)
        check(shown(page, key) == stages, f'{title} asks for {shown(page, key)}')
        text = row.inner_text()
        for stage in set(NAMES) - set(stages):
            check(NAMES[stage] + ' documents' not in text, f'{title} names the other stage.')
        w.step(title + ' - documents of a requirement', 'client')
        for stage in stages:
            card = page.get_by_test_id(f'stage-{stage}-{key}')
            titled = card.get_by_role('button', name='Upload')
            if titled.count():
                with page.expect_file_chooser() as chosen:
                    titled.first.click()
                chosen.value.set_files(dict(name=stage + '.pdf', mimeType='application/pdf', buffer=pdf(stage)))
            else:
                page.get_by_test_id('criterion-' + key).get_by_label('Evidence type').select_option(stage + '\n')
                w.pick('client', page.get_by_test_id('evidence-upload-' + key), stage + '.pdf', pdf(stage))
            with page.expect_response(lambda r: r.request.method == 'POST' and r.url.endswith('/files')) as answer:
                page.get_by_test_id('evidence-upload-' + key).click()
            check(answer.value.json()['stage'] == stage, f"{stage} was stored as {answer.value.json()['stage']}")
            card.get_by_text('(1 uploaded)').wait_for()
            w.settle('client')
        w.step(title + ' - uploaded', 'client')

    # What is still missing names its stage, and the phone shows both lists too.
    page.get_by_test_id('met-' + key).check()
    w.settle('client')
    gaps = assessment(w)['missing_evidence']
    check(any('· Precertification' in g for g in gaps) and any('· Certification' in g for g in gaps), f'The gaps do not name both stages: {gaps[:4]}')
    page.set_viewport_size(PHONE)
    opened(w, page, address, key)
    check(shown(page, key) == stages, 'The phone does not show both stages.')
    w.step('both stages on a phone', 'client')
    w.go('client', '/portal/projects/new/IGBC')
    w.step('form on a phone', 'client')
    page.set_viewport_size(WIDE)

    # The project room offers the documents of both stages.
    w.go('client', '/portal/projects/{project}?credit=' + key)
    kind = page.get_by_label('Document type')
    kind.wait_for()
    check([t for t in kind.locator('option').all_inner_texts() if 'Supporting evidence' in t] == [n + ' · Supporting evidence' for n in NAMES.values()], 'The project room does not offer both stages.')
    kind.select_option('Certification\n')
    page.get_by_label('Evidence', exact=True).set_input_files(dict(name='room.pdf', mimeType='application/pdf', buffer=pdf('room')))
    page.get_by_role('button', name='Upload evidence').click()
    page.get_by_text('room.pdf').first.wait_for()
    w.settle('client')
    w.step('room upload for certification', 'client')
    stored = page.evaluate("""async ([id, key]) => (await (await fetch(`/api/client/projects/${id}`, {credentials: 'include'})).json()).evidence[key]""", [w.vars['project'], key])
    check([f['stage'] for f in stored if f['original_name'] == 'room.pdf'] == ['Certification'], 'The room stored another stage.')


if __name__ == '__main__':
    sys.exit(run({'submission stages': journey}, 'REACT_APP_FILE_EDITING'))
