import {test} from 'node:test';
import assert from 'node:assert/strict';
import {roleHome,roleAllows,loginDestination} from '../src/lib/sessionPolicy.mjs';
for(const [role,home] of Object.entries({admin:'/admin',client:'/portal/dashboard',reviewer:'/reviewer/dashboard',auditor:'/auditor'})) {
 test(`${role}: home and cross-role redirect`,()=>{assert.equal(roleHome(role),home);assert.equal(loginDestination(role,home),home);for(const other of ['/admin/settings','/portal/energy','/reviewer/account','/auditor']) {if(!roleAllows(role,other)) assert.equal(loginDestination(role,other),home);} });
 test(`${role}: reject login and external redirects`,()=>{for(const path of ['/admin/login','/portal/login','https://example.com','//example.com','/administrator','/portal-other',undefined]) assert.equal(loginDestination(role,path),home);});
}
