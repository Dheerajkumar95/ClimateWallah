// Production bundle, synthetic API responses, no accounts or outbound mail.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs/promises');
const path=require('node:path');
const root=path.resolve('build');
const project={id:'p',name:'Green business centre',status:'under_review',project_type:'Commercial',occupancy_type:'owner'};
const longProject={...project,name:'Green business centre · '+ 'CommercialTower'.repeat(5),claimed_total:20,total_max:100,band:'Uncertified'};
const row={id:'water',code:'WC 1',name:'Water management',mandatory:false,max_points:4};
const section={id:'wc',name:'Water Conservation',slug:'water',max_points:20,state:'complete',criteria:[row],review_keys:['water']};
const score={claimed_total:3,total_max:100,band:'Pending',categories:{wc:3}};
const decision={status:'Changes requested',feedback:'Attach updated plan'};
const member={id:'m',name:'Ananya Kumar',email:'ananya.long.address@example.com',designation:'Architect',level:'viewer',status:'active',uid:'u',history:[]};
const state={...project,me:'demo',role:'owner',decisions:{water:decision},sections:[section],responses:{water:{claimed_points:3}},evidence:{},version:'v1',members:[],stage:'precertification'};
async function run(){
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH});
  const failures=[];
  try{
    for(const [width,height] of [[360,800],[390,844],[768,1024],[1366,768],[1536,960],[1920,1080],[2560,1440]]){
      const context=await browser.newContext({viewport:{width,height},reducedMotion:'reduce'});
      const page=await context.newPage();
      page.setDefaultTimeout(7000);
      const errors=[];
      page.on('pageerror',e=>console.error(e.message) || errors.push(e.message));
      let role='client',submitted=false;
      const planName='Revised_'+'CommercialFloor'.repeat(12)+'.pdf';
      const evidence={id:'ev1',original_name:planName,filename:'saved.pdf',stage:'precertification',uploaded_by:'demo'};
      const events=Array.from({length:16},(_,index)=>({event:'Update '+index,actor:longProject.name,at:'2026-01-01T05:00:00Z'}));
      const audit={id:'a',name:'East tower',status:'draft',expected_bills:12,confirmed_bills:1};
      const dashboard=(audits,projects)=>({
        audits,projects,period_label:'2026',buildings:[],visits:[],actions:[],activity:[],
        stats:{audits:audits.length,active_audits:audits.length,completed_audits:0,
          projects:projects.length,active_projects:projects.length,completed_projects:0,
          expected_bills:12*audits.length,confirmed_bills:audits.reduce((n,a)=>n+a.confirmed_bills,0),
          total_kwh:1200,missing_bills:11*audits.length},
        monthly:Array.from({length:12},(_,i)=>({
          month:'2026-'+String(i+1).padStart(2,'0'),confirmed:i===2?0:1,expected:1,
          kwh:[1200,0,null,800,1000][i]??null,payable:i===0?3210:null,
          ...(i===0?{voltage_min:230,voltage_max:415,voltage_records:2}:{})
        }))
      });
      let preparing=false, authorized=false, expert=null, feeDue=width===360 || width===1366;
      let drafts=[{...audit,can_delete:true}];
      let preferences;
      let overview=dashboard([], [project]);
      await page.route('**/*',async r=>{
        const url=new URL(r.request().url()),p=url.pathname;
        if(!['localhost','127.0.0.1'].includes(url.hostname))return r.abort();
        if(p.startsWith('/api/')){
          if(p==='/api/energy/audits/a' && r.request().method()==='DELETE'){
            assert.equal(r.request().postDataJSON().confirmation,'DELETE');
            drafts=[];
            return r.fulfill({json:{status:'deleted'}});
          }
          if (p==='/api/collaboration/p/draft-work') {
            if (r.request().method()==='GET') return r.fulfill({json:{status:'draft'}});
            const input=r.request().postDataJSON();
            if (input.action==='request_expert' && feeDue) return r.fulfill({status:402,json:{detail:{
              product:'certification',service:'expert',label:'Building certification - Expert assistance',
              subtotal_paise:10000,gst_paise:1800,gst_rate:18,total_paise:11800}}});
            if (input.action==='request_expert' && input.confirmed) expert={note:input.note};
            authorized=!!expert || input.action==='authorize';
            return r.fulfill({json:{draft_authorized:authorized}});
          }
          if(p==='/api/workspace/dashboard/preferences' && r.request().method()==='PUT'){
            preferences=r.request().postDataJSON();
            return r.fulfill({json:preferences});
          }
          const data={
            '/api/workspace/dashboard':{...overview,preferences},
            '/api/reviewer/account':{profile:{role,name:'Ananya',reviewer_status:'approved',requires_subscription:true},
              subscription:{status:'active',active:true,days_remaining:3,ends_at:'2027-02-12T00:00:00Z'},
              limits_enabled:true,usage:2,limit:2,period:'2026-12',earning_totals:{},
              plan_quote:{plan_days:30,total_paise:11800,subtotal_paise:10000,gst_rate:18,gst_paise:1800}},
            '/api/reviewer/notifications':[],
            '/api/payments/methods':{mode:'live',razorpay_enabled:true},
            '/api/admin/portal/payment-settings':{mode:'test',revision:0,can_manage:true},
            '/api/admin/portal/billing-settings':{paid_mode:false,can_price:true,gst_rate:18,reviewer_plan_days:30,area_tiers:[{id:'one',label:'Small',max_sqft:2000,base_paise:10000}]},
            '/api/admin/overview':{cards:['total','active','pending','completed'],updated:'2026-12-24T09:30:00Z',
              days:Array.from({length:14},(_,i)=>'2026-12-'+(10+i)),
              series:Object.fromEntries(['total','active','pending','completed','revenue'].map((k,j)=>[k,Array.from({length:14},(_,i)=>(i+1)*[6,1,2,3,120000][j])])),
              queue:[{module:'energy',id:'a',name:'East tower',status:'submitted'}],recent:[]},
            '/api/admin/overview/cards':p==='/api/admin/overview/cards'?r.request().postDataJSON():{},
            '/api/admin/portal/earnings':[{id:'e16',status:'pending',project_name:'Final audit',kind:'energy_audit',reviewer:{name:'Assigned professional'},gross_paise:12500,base_paise:12500,gst_rate:0}],
            '/api/admin/portal/payouts':[],
            '/api/admin/portal/billing-report':{total:1,page_size:10,can_export:true,
              groups:[{_id:{service:'energy',state:'successful'},gross:50000,refund:10000,count:1}],
              rows:[{id:'order',name:'Demo customer',reference:'pay_long_transaction_identifier_001',service:'energy',
                state:'successful',amount_paise:50000,refunded_paise:10000,created_at:'2026-12-23T00:00:00Z'}]},
            '/api/admin/portal/billing-report/balances':[{_id:{kind:'energy_audit',status:'pending'},amount:12500}],
            '/api/admin/portal/certification-projects':[{...project,reviewer_id:'old',reviewer:{name:'Original'},claimed_total:3,total_max:100}],
            '/api/admin/portal/certification-projects/p':{...project,reviewer_id:'old',reviewer:{name:'Original'},assignment_version:1},
            '/api/admin/portal/certification-projects/assignment/options':[{id:'new',name:'New reviewer',available:true,max_workload:5,active_assignments:1}],
            '/api/access/admins':{accounts:[],modules:['certification','energy','billing'],actions:{finalize:'certification'}},
            '/api/energy/shared':[],
            '/api/energy/audits/a/room':{me:'demo',name:'East tower',role:'owner'},
            '/api/energy/audits/a/room/feed':{revision:'r',unread:['Meeting','Action'],rows:[
              {id:'m',kind:url.searchParams.get('kind'),body:url.searchParams.get('kind')+' audit item',
               created_at:'2026-01-01T00:00:00Z',due:'2099-01-01T00:00:00Z',sender:'demo',name:'Ananya',
               role:'client',delivered:['b'],seen:['b']}]},
            '/api/energy/audits/a/room/activity':{items:[{actor:'Ananya',at:'2026-01-01T00:00:00Z',kind:'Action completed',before:{status:'Open'},after:{status:'Completed'}}],more:false},
            '/api/energy/audits/a/access':{team:[member,{...member,uid:'b',id:'b',name:'Nisha'}],
              version:1,history:[],members:[],sections:[{id:'site',title:'Project and site'},{id:'11_Energy_Bills',title:'Monthly bills'}],
              presets:{viewer:{site:'view','11_Energy_Bills':'view'}}},
            '/api/energy/audits':role==='client'?drafts:[],
            '/api/energy/audits/a':{...audit,name:longProject.name,status:'reviewed',start:'2026-01',
              assignee:{name:longProject.name},report:{status:'ready',summary:{confirmed_bills:12,total_kwh:456789,total_payable:9876543}}},
            '/api/client/projects/p/assessment/water':{section,sections:[section],summary:longProject,score:{...score,band:'Uncertified'},editable:false},
            '/api/auth/me':{role,super_admin:role==='admin',id:'demo',name:'Ananya',active:true},
            '/api/auth/csrf':{csrf_token:'fixture'},
            '/api/workspace/notifications':{unread_count:0,items:[]},
            '/api/client/projects':[longProject],
            '/api/reviewer/assignments':[longProject],
            '/api/team':{members:[member],incoming:[],projects:[project]},
            '/api/client/projects/p/assessment':{project:preparing?{...project,status:'draft',draft_authorized:authorized,expert_request:expert,draft_stage:expert?'Awaiting assignment':''}:project,score,sections:[section],timeline:events,decisions:state.decisions},
            '/api/collaboration/p':{...state,evidence:{water:[evidence]}},
            '/api/uploads/evidence/preview/p/evidence/ev1':{pages:1,image:'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII='},
            '/api/collaboration/p/access':{owner:true,team:[member],members:[],version:'v1',sections:[section],
              presets:{viewer:['project','assessment','documents','read_chat'],manager:['project','assessment','documents','read_chat','info']}},
            '/api/collaboration/p/feed':{revision:'r',unread:['Meeting'],rows:[{id:'one',kind:url.searchParams.get('kind'),due:'2099-01-01T00:00:00Z',
              created_at:'2026-12-01T00:00:00Z',seen:[],delivered:[],sender:'other',name:'Test',body:url.searchParams.get('kind')+' item'}]},
            '/api/collaboration/p/activity':{items:[{actor:'Ananya',kind:'Correction',before:{claimed_points:2},after:{claimed_points:3},at:'2026-01-01T00:00:00Z'}]},
            '/api/reviewer/projects/p':{...state,score,template:{categories:[section],total_max:100,thresholds:[]},decisions:{},assisted:true}
          };
          if(p==='/api/collaboration/p/correction/water')submitted=r.request().postDataJSON().reply==='Updated plan';
          return r.fulfill({json:data[p]||{}});
        }
        let file=path.resolve(root,'.'+p);
        if(!file.startsWith(root+path.sep))return r.abort();
        try{await fs.access(file);}catch{file=path.join(root,'index.html');}
        return r.fulfill({path:file});
      });
      async function check(name){
        const overflow=await page.evaluate(()=>[document.documentElement,...document.querySelectorAll('dialog[open]')].filter(n=>n.scrollWidth>n.clientWidth+2).map(n=>[n.nodeName,n.clientWidth,n.scrollWidth]));
        if(overflow.length){
          const detail=await page.evaluate(()=>Array.from(document.querySelectorAll("body *")).filter(n=>n.getBoundingClientRect().right>innerWidth+2&&n.getBoundingClientRect().width>0).map(n=>[n.tagName,String(n.className).slice(0,40),n.getBoundingClientRect().right]).slice(-8));
          console.error(name,width,JSON.stringify(overflow),JSON.stringify(detail));
          failures.push([name,width,overflow]);
        }
        assert.deepEqual(errors,[]);
      }
      const open=async p=>page.goto('http://localhost:3000'+p);
      const home=page.getByTestId('client-enterprise-dashboard');
      const cards=home.locator('.cw-client-cards');
      const card=label=>cards.getByRole('link',{name:label});
      async function overviewCase(audits,projects,label) {
        overview=dashboard(audits,projects);
        await open('/portal/dashboard');
        await home.locator('.cw-client-overview').waitFor();
        assert.equal(await home.getByText(/Create AI Energy Audit|Open AI Energy Audit/).count(),0);
        await check(label);
      }
      await overviewCase([], [project], 'certification only');
      assert.equal(await card(/Building Certification/).getAttribute('href'),'/portal/projects');
      assert.doesNotMatch(await home.innerText(),/electricity|energy audit|bill completeness|site visit/i);
      await overviewCase([audit], [project], 'combined overview');
      assert.equal(await cards.locator('a').count(),4);
      assert.equal(await card(/Verified electricity/).getAttribute('href'),'/portal/energy?audit=a&tab=bills');
      const chart=home.getByRole('region',{name:'Energy analytics'});
      const months=chart.locator('.cw-month-target');
      assert.equal(await months.count(),12);
      assert.equal(await chart.locator('.cw-energy-series path[stroke]').count(),2);
      await months.first().hover();
      const tip=chart.getByRole('status');
      assert.match(await tip.innerText(),/1,200 kWh/);
      await months.first().focus();
      await page.keyboard.press('ArrowRight');
      assert.match(await tip.innerText(),/0 kWh/);
      await page.keyboard.press('ArrowRight');
      assert.match(await tip.innerText(),/No verified value/);
      await chart.getByRole('button',{name:'Bars',exact:true}).click();
      assert.equal(await chart.locator('.cw-energy-bar').count(),4);
      await chart.getByRole('button',{name:'₹ INR',exact:true}).click();
      await months.first().click();
      assert.match(await tip.innerText(),/₹3,210/);
      await chart.getByRole('button',{name:'V',exact:true}).click();
      await months.first().click();
      assert.match(await tip.innerText(),/230–415 V/);
      await months.last().click();
      const box=await tip.boundingBox(), bounds=await chart.boundingBox();
      assert.ok(box.x>=bounds.x-1 && box.x+box.width<=bounds.x+bounds.width+1);
      await page.keyboard.press('Escape');
      assert.equal(await tip.count(),0);
      await check('energy chart');
      if(width===360 || width===1366){
        const customize=home.getByRole('button',{name:'Customize',exact:true});
        assert.ok(await customize.evaluate(node=>node.scrollWidth<=node.clientWidth+1));
        const panel=page.getByRole('dialog',{name:'Customize dashboard'});
        await customize.click();
        await panel.getByRole('button',{name:'Move Building Certification up'}).click();
        await panel.getByText('Bill completeness',{exact:true}).click();
        await panel.getByRole('button',{name:'Compact',exact:true}).click();
        await check('customize dashboard');
        await panel.getByRole('button',{name:'Save changes'}).click();
        await panel.waitFor({state:'hidden'});
        await page.reload();
        await cards.waitFor();
        assert.match(await cards.locator('a').first().innerText(),/Building Certification/);
        assert.equal(await cards.locator('a').count(),3);
        assert.ok(await cards.evaluate(node=>node.classList.contains('pref-compact')));
        await customize.click();
        await panel.getByRole('button',{name:'Reset all'}).click();
        await panel.getByRole('button',{name:'Cancel'}).click();
        assert.equal(await cards.locator('a').count(),3);
        await customize.click();
        await panel.getByRole('button',{name:'Reset all'}).click();
        await panel.getByRole('button',{name:'Save changes'}).click();
        await panel.waitFor({state:'hidden'});
        assert.equal(await cards.locator('a').count(),4);
        await overviewCase([], [], 'empty overview');
        assert.equal(await home.locator('.cw-overview-choices a').count(),2);
        assert.equal(await home.locator('.cw-stat-card').count(),0);
        await overviewCase([{...audit,confirmed_bills:0}], [], 'audit only');
        assert.equal(await card(/AI Energy Audit/).getAttribute('href'),'/portal/energy');
        assert.doesNotMatch(await home.innerText(),/building certification|verified electricity|electricity consumption/i);
        await overviewCase([audit,{...audit,id:'b',name:'West tower'}], [], 'multiple audits');
        await cards.getByRole('button',{name:/Verified electricity/}).click();
        const chooser=page.getByRole('dialog',{name:'Monthly bills'});
        assert.equal(await chooser.getByRole('link',{name:/West tower/}).getAttribute('href'),'/portal/energy?audit=b&tab=bills');
        await check('bill selection');
      }
      async function checkSearch(label) {
        const field=page.getByLabel(label,{exact:true}).first();
        await field.waitFor();
        assert.ok(await field.evaluate(input=>{
          const icon=input.closest('.cw-search-control').querySelector('svg').getBoundingClientRect();
          const field=input.getBoundingClientRect();
          return field.left+parseFloat(getComputedStyle(input).paddingLeft)>icon.right &&
            icon.top>=field.top && icon.bottom<=field.bottom;
        }),label);
      }
      // A popup survives Escape and a press outside. Only its button closes it.
      async function closePopup(){
        const shown=page.locator('dialog[open]').last();
        const kept=await page.locator('dialog[open]').count();
        await page.keyboard.press('Escape');
        await page.mouse.click(3,3);
        assert.equal(await page.locator('dialog[open]').count(),kept);
        await shown.getByRole('button',{name:'Close',exact:true}).first().click();
        await page.waitForFunction(count=>document.querySelectorAll('dialog[open]').length<count,kept);
      }
      async function checkFrame(){
        const frame=page.locator('dialog[open] .cw-body > .cw-room[data-pane]');
        assert.ok(await frame.evaluate(el=>getComputedStyle(el).borderLeftWidth==='0px' && getComputedStyle(el).boxShadow==='none'));
      }
      await open('/portal/energy?audit=a&tab=reports');
      await page.getByRole('button',{name:'Project chat'}).click();
      const auditRoom=page.getByRole('dialog',{name:'Project chat'});
      await auditRoom.getByText('Message audit item').waitFor();
      await auditRoom.getByText('✓✓ Read by 1').waitFor();
      await auditRoom.locator('[aria-label="Unread"]').first().waitFor();
      assert.ok(await auditRoom.evaluate(el=>el.classList.contains('cw-popup')));
      await check('audit discussion');
      await auditRoom.getByRole('button',{name:/Meetings/}).click();
      await auditRoom.getByText('Meeting audit item').waitFor();
      assert.equal(await auditRoom.getByText('Message audit item').count(),0);
      assert.ok(await auditRoom.getByText('Mark complete').isDisabled());
      await check('audit meetings');
      await closePopup();
      await page.getByRole('button',{name:'Activity history'}).click();
      await page.getByText('Action completed').click();
      await page.locator('.cw-diff').getByText('Before').waitFor();
      await check('audit changes');
      await closePopup();
      await page.getByRole('button',{name:'Team & access'}).click();
      const teamPanel=page.getByRole('dialog',{name:'Team & access'});
      await teamPanel.getByLabel('Select all shown (2)').check();
      await teamPanel.getByLabel('Edit Monthly bills').check();
      await teamPanel.getByLabel(/Project chat/).check();
      assert.equal(await teamPanel.getByLabel('Project role').inputValue(),'custom');
      await teamPanel.getByRole('button',{name:'Apply access (2)'}).waitFor();
      await check('audit permissions');
      await teamPanel.getByRole('button',{name:'Permission history'}).click();
      await teamPanel.getByText('No access changes yet.').waitFor();
      await open('/portal/energy');
      await checkSearch('Find an audit');
      const removeDraft=page.getByRole('button',{name:'Delete draft East tower'});
      await removeDraft.click();
      const popup=page.getByRole('dialog',{name:'Delete audit draft?'});
      const confirmDelete=popup.getByRole('button',{name:'Delete draft'});
      await popup.getByLabel('Type DELETE to confirm').fill('delete');
      assert.ok(await confirmDelete.isDisabled());
      await check('confirm removal');
      await popup.getByText('Cancel',{exact:true}).click();
      await removeDraft.click();
      await popup.getByLabel('Type DELETE to confirm').fill('DELETE');
      await confirmDelete.click();
      await page.getByText('Your audits will appear here').waitFor();
      assert.equal(drafts.length,0);
      await open('/portal/projects');
      await checkSearch('Find project');
      await page.getByLabel('Find project').fill('Green');
      await page.getByTestId('project-card-p').waitFor();
      await check('client project search');
      await open('/portal/projects/p/assessment/water');
      await page.getByTestId('section-total-score').waitFor();
      const band=await page.locator('.cw-section-score').getByText('Uncertified',{exact:true}).boundingBox();
      const bar=await page.locator('.cw-section-score .cw-progress-track').boundingBox();
      assert.ok(band.y+band.height+6<=bar.y,'score badge clears progress bar');
      await check('section progress');
      await open('/portal/team');
      await page.getByLabel('Manage Ananya Kumar').click();
      await page.getByText('Project access',{exact:true}).waitFor();
      await check('member');
      await closePopup();
      await page.getByRole('button',{name:'Invite member'}).click();
      await page.getByText('Send invitation').waitFor();
      await check('invite');
      preparing=true;
      await open('/portal/projects/p');
      await page.getByRole('button',{name:'Authorize draft assignment'}).click();
      const consent=page.getByRole('dialog',{name:'Authorize draft assignment'});
      await consent.waitFor();
      await check('draft consent');
      await consent.getByRole('button',{name:'Confirm',exact:true}).click();
      await page.getByRole('button',{name:'Cancel authorization'}).waitFor();
      assert.ok(authorized);
      await page.getByRole('button',{name:'Request Expert Assistance'}).click();
      const request=page.getByRole('dialog',{name:'Request Expert Assistance'});
      await request.getByLabel('Project brief').fill('Prepare all credits');
      await check('expert assistance confirmation');
      await request.getByRole('button',{name:'Confirm request'}).click();
      if(feeDue){
        const payment=page.getByRole('dialog',{name:'Confirm payment'});
        await payment.getByText('Pay via Razorpay').waitFor();
        await check('assistance fee breakdown');
        await payment.getByText('Cancel').click();
        assert.equal(expert,null);
        assert.equal(await request.getByLabel('Project brief').inputValue(),'Prepare all credits');
        feeDue=false;
        await request.getByRole('button',{name:'Confirm request'}).click();
      }
      await page.getByText('Client brief · Prepare all credits').waitFor();
      assert.equal(await page.getByRole('button',{name:/Cancel authorization|Request Expert Assistance/}).count(),0);
      await check('expert request pending');
      preparing=false;
      await open('/portal/projects/p?credit=water');
      const assessment=page.getByRole('dialog',{name:'Assessment',exact:true});
      await assessment.getByText('Reviewer feedback').waitFor();
      const resubmit=assessment.getByText('Resubmit correction');
      assert.ok(await resubmit.isDisabled());
      assert.equal(await assessment.getByText('Download').getAttribute('href').then(h=>h.endsWith('/uploads/evidence/p/saved.pdf')),true);
      await assessment.getByText('Preview',{exact:true}).click();
      const preview=page.getByRole('dialog',{name:planName,exact:true});
      await preview.getByAltText('Page 1').waitFor();
      await check('long attachment preview');
      await preview.getByRole('button',{name:'Close',exact:true}).click();
      await preview.waitFor({state:'hidden'});
      await page.getByLabel('Reply',{exact:true}).fill('Updated plan');
      await assessment.locator('input[type=file]').setInputFiles({name:planName,mimeType:'application/pdf',buffer:Buffer.from('fixture')});
      assert.ok(await resubmit.isDisabled());
      await check('selected long attachment');
      await assessment.getByText('Clear',{exact:true}).click();
      assert.ok(await resubmit.isEnabled());
      await checkFrame();
      await check('correction');
      await Promise.all([page.waitForResponse(res=>res.url().endsWith('/correction/water')),page.getByText('Resubmit correction').click()]);
      assert.equal(submitted,true);
      await closePopup();
      await page.locator('dialog[open]').waitFor({state:'hidden'});
      await page.getByTestId('project-timeline').waitFor();
      assert.equal(await page.getByText(/Official certification is issued separately/).count(),0);
      if(width>1250){
        const card=await page.getByTestId('overview-section-water').boundingBox();
        const timeline=await page.locator('.cw-project-history .cw-panel').boundingBox();
        assert.ok(Math.abs(card.y-timeline.y)<=2, 'timeline alignment');
      }
      const entries=page.getByTestId('project-timeline').locator('li');
      assert.equal(await entries.count(),5);
      await page.getByText('Show 10 more',{exact:true}).click();
      assert.equal(await entries.count(),15);
      await page.getByText('Show 1 more',{exact:true}).click();
      assert.equal(await entries.count(),16);
      await check('overview');
      await page.getByLabel('Activity history').click();
      await page.locator('.cw-event summary').click();
      await page.locator('.cw-diff').waitFor();
      await check('activity');
      await closePopup();
      await page.getByRole('button',{name:'Project chat'}).click();
      await page.getByText('Message item',{exact:true}).waitFor();
      await page.getByRole('button',{name:/Meetings/}).click();
      await page.getByText('Meeting item',{exact:true}).waitFor();
      assert.equal(await page.getByText('Message item',{exact:true}).count(),0);
      assert.equal(await page.getByText('Mark complete').isDisabled(),true);
      await check('meeting');
      await closePopup();
      await page.getByRole('button',{name:'Team & access'}).click();
      const teamSearch=page.getByLabel('Search team',{exact:true});
      await teamSearch.fill('unknown person');
      await page.getByText('No matching members').waitFor();
      await page.getByText('Clear search',{exact:true}).click();
      assert.equal(await teamSearch.inputValue(),'');
      await page.getByLabel(/Select all results/).check();
      await page.getByLabel('Project role').selectOption('manager');
      await page.getByRole('checkbox',{name:/Submit for review/}).check();
      const panel=page.locator('dialog[open].cw-popup');
      await panel.getByRole('button',{name:'Close',exact:true}).first().focus();
      const selectAll=page.getByLabel(/Select all results/);
      assert.equal(await selectAll.evaluate(el=>getComputedStyle(el).borderRadius),'6px');
      assert.equal(await selectAll.isChecked(),true);
      assert.equal(await panel.locator('.cw-search-control').evaluate(el=>{
        const input=el.querySelector('input');
        const icon=el.querySelector('svg');
        return input.getBoundingClientRect().left+parseFloat(getComputedStyle(input).paddingLeft)>icon.getBoundingClientRect().right;
      }),true);
      await checkFrame();
      await check('permissions');
      await closePopup();
      await panel.waitFor({state:'hidden'});
      role='reviewer';
      await open('/reviewer/account');
      await page.getByText('3 days remaining',{exact:true}).waitFor();
      await page.getByText(/Monthly limit reached/).waitFor();
      await page.getByRole('button',{name:'Extend plan'}).waitFor();
      await check('professional plan');
      await open('/reviewer/assignments');
      await page.getByTestId('assignment-p').waitFor();
      await check('review queue');
      await open('/reviewer/projects/p');
      await page.getByRole('button',{name:'Approve',exact:true}).click();
      await page.getByText('Confirm approval').waitFor();
      await check('review');
      role='admin';
      await open('/admin');
      const operations=page.getByTestId('admin-enterprise-dashboard');
      await operations.getByText('Revenue overview').waitFor();
      await operations.getByRole('button',{name:'Projects',exact:true}).click();
      await operations.getByText('Project volume').waitFor();
      await check('enterprise overview');
      await operations.getByRole('button',{name:/Compare status/}).click();
      await page.getByRole('table',{name:'Project status by creation period'}).waitFor();
      await closePopup();
      await operations.getByRole('button',{name:'Customize'}).click();
      const editCards=page.getByRole('dialog',{name:'Customize overview'});
      await editCards.getByRole('checkbox',{name:'Completed'}).uncheck();
      await editCards.getByRole('checkbox',{name:'Revenue'}).check();
      await editCards.getByText('Save changes').click();
      await editCards.waitFor({state:'hidden'});
      await operations.getByRole('button',{name:/East tower/}).click();
      await page.getByText('Open project list ↗').waitFor();
      await check('overview project details');
      await open('/admin/certification/projects');
      await checkSearch('Filter projects');
      await page.getByLabel('Filter projects').fill('Green');
      await page.getByTestId('cert-project-row-p').waitFor();
      await check('admin assignments');
      await page.getByTestId('assign-open-p').click();
      await page.getByTestId('assign-reviewer-new').click();
      const transfer=page.getByTestId('assign-confirm-btn');
      assert.ok(await transfer.isDisabled());
      await page.getByPlaceholder('Explain why this assignment is changing').fill('Schedule conflict');
      await page.getByText(/End the current professional/).click();
      assert.ok(await transfer.isEnabled());
      await check('reassignment confirmation');
      await open('/admin/certification/access');
      await page.getByLabel('Manage certification').check();
      assert.ok(await page.getByLabel('View certification').isChecked());
      await check('admin permissions');
      await open('/admin/certification/billing');
      const live=page.getByRole('radio',{name:/Live Mode/});
      await live.waitFor();
      await page.getByText('Part refunded',{exact:true}).waitFor();
      const csvButton=page.getByRole('button',{name:'Export CSV'});
      await page.getByLabel('Search transactions').fill('pay_long');
      assert.ok(await csvButton.isDisabled());
      const filterRequest=page.waitForRequest(req=>req.url().includes('billing-report?') && req.url().includes('q=pay_long'));
      await page.getByRole('button',{name:'Apply filters'}).click();
      await filterRequest;
      await csvButton.waitFor();
      assert.ok(await csvButton.isEnabled());
      assert.ok(await page.getByRole('button',{name:'Review earning'}).isDisabled());
      assert.ok(await page.getByRole('radio',{name:/Test Mode/}).isChecked());
      assert.equal(await page.getByText(/QR \/ UPI/).count(),0);
      await live.check();
      const save=page.getByRole('button',{name:'Save payment settings'});
      assert.ok(await save.isDisabled());
      await page.getByLabel(/I confirm that Live Mode/).check();
      assert.ok(await save.isEnabled());
      await page.getByLabel('Key secret',{exact:true}).fill('synthetic');
      assert.ok(await save.isDisabled());
      const prices=page.getByLabel('Expert assistance (₹)',{exact:true});
      assert.equal(await prices.count(),2);
      assert.equal(await prices.last().inputValue(),'100');
      await prices.first().fill('75');
      assert.equal(await prices.last().inputValue(),'100');
      await page.getByLabel('Auditor fee (₹)',{exact:true}).fill('399');
      assert.equal(await page.getByLabel('Reviewer fee (₹)',{exact:true}).inputValue(),'299');
      await check('Razorpay settings');
      role='auditor';
      await open('/auditor/energy');
      await page.getByText('Your audits will appear here').waitFor();
      await checkSearch('Find an audit');
      await check('auditor');
      await open('/auditor/energy?audit=a&tab=reports');
      await page.locator('.ea-results-summary').waitFor();
      const actions=page.locator('.ea-report-actions button');
      assert.ok(await actions.count()>=2);
      const [first,second]=await Promise.all([actions.first().boundingBox(),actions.nth(1).boundingBox()]);
      assert.ok(first.x+first.width<=second.x+1 || first.y+first.height<=second.y+1,'report actions overlap');
      await check('audit report');
      if (width===1366) {
        role='client';
        let state='interrupted', renewals=0;
        const principal={id:'demo',email:'client@example.com',role,name:'Ananya',active:true};
        await page.route('**/api/auth/**',async route=>{
          const req=route.request();
          const path=new URL(req.url()).pathname;
          const ok=json=>route.fulfill({json});
          const reject=status=>route.fulfill({status,json:{detail:'Session unavailable'}});
          if(path==='/api/auth/me'){
            if(state==='interrupted') return reject(503);
            return state==='ok' ? ok(principal) : reject(401);
          }
          if(path.endsWith('csrf')) return ok({csrf_token:'fixture'});
          if(path==='/api/auth/refresh'){
            assert.equal(req.headers()['x-csrf-token'],'fixture');
            renewals++;
            if(state==='expired') return reject(401);
            state='ok';
            return ok({expires_at:Date.now()/1000+604800,access_until:Date.now()/1000+900});
          }
          if(path==='/api/auth/login'){state='ok';return ok(principal);}
          return route.fallback();
        });
        await open('/portal/projects');
        await page.getByText(/Connection interrupted/).first().waitFor();
        assert.ok(page.url().endsWith('/portal/projects'));
        state='renew';
        await page.getByRole('button',{name:'Retry',exact:true}).first().click();
        await page.getByLabel('Find project').waitFor();
        assert.equal(renewals,1);
        await page.getByLabel('Find project').fill('Green');
        state='expired';
        await page.evaluate(()=>window.dispatchEvent(new Event('online')));
        const locked=page.getByRole('dialog',{name:'Session expired'});
        await locked.waitFor();
        await locked.getByLabel('Password').fill('fixture-only');
        await locked.getByRole('button',{name:'Sign in and continue'}).click();
        await locked.waitFor({state:'hidden'});
        assert.equal(await page.getByLabel('Find project').inputValue(),'Green');
        // Use a second same-origin tab to notify this tab of a manual logout.
        const sibling=await context.newPage();
        await sibling.route('**/*',r=>r.fulfill({contentType:'text/html',body:'<p>Other tab</p>'}));
        await sibling.goto('http://localhost:3000/session-peer');
        await sibling.evaluate(()=>localStorage.setItem('cw:session:v1',JSON.stringify({type:'logout',at:Date.now()})));
        await page.waitForURL('**/portal/login');
        await sibling.close();
        await check('session recovery and cross-tab logout');
      }
      console.log('Workspace checked',width,height);
      await context.close();
    }
    assert.deepEqual(failures,[]);
  }finally{await browser.close();}
}
run().catch(e=>{console.error(e);process.exitCode=1;});
