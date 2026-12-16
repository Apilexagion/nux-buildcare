import { afterEach, describe, expect, it, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import * as api from '../src/lib/projects'
import type { ProjectDetail, ProjectInput, ProjectMember, ProjectSession } from '../src/lib/projects'
import { useProjectList, useProjectWorkspace } from '../src/lib/useProjects'
import { changeCity, changeDistrict, changeProvince, emptyRegion, getRegions, regionLabel } from '../src/lib/regions'
import type { RegionCatalog } from '../src/lib/regions'
const actor:ProjectSession={authenticated:true,bound:true,userId:'actor',provider:'wecom',role:'PROJECT_MANAGER',csrfToken:'fixture-csrf'}
const region={dataVersion:'fixture-v1',provinceCode:'110000',provinceName:'夹具省',cityName:undefined,districtCode:'110101',districtName:'夹具区',manualCity:false,manualDistrict:false}
const detail:ProjectDetail={id:'project-id',name:'夹具项目',code:'FIXTURE',status:'PREPARING',managerId:actor.userId,managerName:'夹具经理',version:3,
  region,detailAddress:'夹具地址',projectDate:'2026-12-07',contactName:'夹具联系人',contactPhone:'000',areaSquareMeters:'123.40',
  capabilities:{editBase:false,changeStatus:false,transferManager:false,manageMembers:true,viewContacts:true},transferCoverage:{businessItemsIntegrated:false,pendingModules:['rectifications','aftersales','todos']}}
const member:ProjectMember={id:'member-id',displayName:'夹具成员',role:'CUSTOMER',bound:false,status:'ACTIVE',boundProviders:[],preferredProvider:'wechat',currentManager:false}
const invitation={id:'invite-id',provider:'wechat',verificationCode:'123456',expiresAt:'2026-12-07T12:00:00Z',deliveryInstruction:'单独交付'}
const input:ProjectInput={name:'修改名称',region:{...region,dataVersion:'historical-version'},detailAddress:'夹具地址',projectDate:'2026-12-07',contactName:'夹具联系人'}
function response(value:unknown,status=200){return new Response(status===204?null:JSON.stringify(value),{status,headers:{'Content-Type':'application/json'}})}
function sequence(...values:Array<unknown|Response>){const fetch=vi.fn();values.forEach(value=>fetch.mockResolvedValueOnce(value instanceof Response?value:response(value)));vi.stubGlobal('fetch',fetch);return fetch}
const paged=(items:unknown[],page=1,total=items.length)=>({items,total,page,pageSize:20})
afterEach(()=>vi.unstubAllGlobals())

describe('项目身份与目录',()=>{
  it.each([{authenticated:false},{...actor,bound:false},{...actor,role:'AFTERSALES_REVIEWER'},{...actor,role:'MEMBER'},{...actor,csrfToken:undefined},{...actor,userId:undefined}])('不完整或禁止身份不读取项目数据 %j',async session=>{
    const fetch=sequence(session.authenticated?session:response({code:'LOGIN',message:'请登录'},401))
    const model=useProjectList({q:'',status:'',page:1,pageSize:20});await model.load()
    expect(fetch).toHaveBeenCalledTimes(1);expect(model.items.value).toEqual([]);expect(model.session.value).toBeNull();expect([401,403]).toContain(model.error.value?.status)
  })
  it.each(['SUPER_ADMIN','ADMIN','PROJECT_MANAGER','DESIGNER','WORKER','CUSTOMER'])('六类真实绑定身份可请求其授权目录 %s',async role=>{
    const fetch=sequence({...actor,role},paged([detail]))
    const model=useProjectList({q:' 项目 & A ',status:'PAUSED',page:2,pageSize:20});await model.load()
    const url=new URL(String(fetch.mock.calls[1]?.[0]),'https://fixture.invalid')
    expect(url.pathname).toBe('/api/v1/projects');expect(Object.fromEntries(url.searchParams)).toEqual({q:'项目 & A',status:'PAUSED',page:'2',pageSize:'20'})
    expect(model.items.value[0]?.id).toBe(detail.id)
  })
  it.each([401,403,409])('目录失败清除旧结果及身份 %d',async status=>{
    sequence(actor,paged([detail]),actor,response({code:'CHANGED',message:'变更'},status))
    const model=useProjectList({q:'',status:'',page:1,pageSize:20});await model.load();expect(model.items.value).toHaveLength(1);await model.load()
    expect(model.items.value).toEqual([]);expect(model.total.value).toBe(0);expect(model.session.value).toBeNull();expect(model.error.value?.status).toBe(status)
  })
  it('只有管理角色具有新增入口',()=>{
    expect(api.canCreateProject(actor)).toBe(false);expect(api.canCreateProject({...actor,role:'ADMIN'})).toBe(true);expect(api.canCreateProject({...actor,role:'SUPER_ADMIN'})).toBe(true)
    expect(api.directoryAllowed({...actor,role:'AFTERSALES_REVIEWER'})).toBe(false)
  })
  it('安全保留筛选分页和返回上下文，拒绝外部返回地址',()=>{
    expect(api.projectFilters({q:'项目',status:'COMPLETED',page:'3',pageSize:'40'})).toEqual({q:'项目',status:'COMPLETED',page:3,pageSize:40})
    expect(api.projectFilters({q:['a'],status:'BAD',page:'-1',pageSize:'10000'})).toEqual({q:'',status:'',page:1,pageSize:20})
    expect(api.directoryReturn('/projects?q=x&page=3')).toBe('/projects?q=x&page=3')
    for(const value of ['https://evil.invalid','//evil.invalid','/projects/other','/projects#x','/projects%3Fbad',null])expect(api.directoryReturn(value)).toBe('/projects')
  })
})

describe('项目合同与敏感字段',()=>{
  it('面积输入边界与后端一致，允许空值及最多12位整数、2位小数',()=>{
    for(const value of ['', '0', '0.00', '123.45', '999999999999.99'])expect(api.validProjectArea(value)).toBe(true)
    for(const value of ['01', '-1', '1.234', '1000000000000', '1e2', '.5', '1.', 'NaN'])expect(api.validProjectArea(value)).toBe(false)
  })
  it('非联系人权限即使收到额外字段也不向页面返回',async()=>{
    sequence({...detail,capabilities:{...detail.capabilities,viewContacts:false}})
    const value=await api.getProject(detail.id);expect(value.contactName).toBeUndefined();expect(value.contactPhone).toBeUndefined();expect(value.managerName).toBe(detail.managerName)
  })
  it.each([{...detail,status:'OTHER'},{...detail,version:0},{...detail,capabilities:{}},{...detail,areaSquareMeters:123},{...detail,region:{...region,manualCity:'false'}}])('拒绝无法解释的项目数据',async value=>{
    sequence(value);await expect(api.getProject(detail.id)).rejects.toMatchObject({code:'INVALID_RESPONSE'})
  })
  it('创建、编辑、状态与交接分别使用CSRF、真实版本和独立接口',async()=>{
    const fetch=sequence(detail,detail,detail,detail)
    const admin={...actor,role:'SUPER_ADMIN' as const}
    await api.createProject({...input,status:'PREPARING',managerId:'manager'},admin)
    await api.updateProject(detail.id,api.projectEditPayload(input,false),detail.version,admin)
    await api.setProjectStatus(detail,'PAUSED',admin);await api.transferProject(detail,'new-manager','夹具交接原因',admin)
    expect(fetch.mock.calls.map(call=>[call[0],call[1].method])).toEqual([['/api/v1/projects','POST'],['/api/v1/projects/project-id','PATCH'],['/api/v1/projects/project-id/status','PATCH'],['/api/v1/projects/project-id/transfer','POST']])
    expect(JSON.parse(fetch.mock.calls[2]?.[1].body)).toEqual({status:'PAUSED',expectedVersion:3})
    expect(JSON.parse(fetch.mock.calls[3]?.[1].body)).toEqual({managerId:'new-manager',reason:'夹具交接原因',expectedVersion:3})
    for(const call of fetch.mock.calls){expect(new Headers(call[1].headers).get('X-CSRF-Token')).toBe(actor.csrfToken);expect(call[1].credentials).toBe('same-origin');expect(call[1].cache).toBe('no-store')}
  })
  it('旧区划版本未改地区时只更新基础名称，不重提或伪升级快照',async()=>{
    const payload=api.projectEditPayload(input,false);expect(payload).not.toHaveProperty('region');expect(payload.name).toBe('修改名称')
    const fetch=sequence(detail);await api.updateProject(detail.id,payload,3,{...actor,role:'SUPER_ADMIN'})
    const body=JSON.parse(fetch.mock.calls[0]?.[1].body);expect(body).not.toHaveProperty('region');expect(input.region.dataVersion).toBe('historical-version');expect(body).toMatchObject({name:'修改名称',expectedVersion:3})
    expect(api.projectEditPayload(input,true).region?.dataVersion).toBe('historical-version')
  })
  it('市级缺层允许null，不编造同名城市',async()=>{
    sequence({...detail,region:{...region,cityCode:null,cityName:null}})
    const data=await api.getProject(detail.id);expect(data.region.cityCode).toBeUndefined();expect(data.region.cityName).toBeUndefined();expect(regionLabel(data.region)).toBe('夹具省 / 夹具区')
  })
})

describe('项目范围成员、候选和邀请',()=>{
  it('项目邀请仅开放未绑定普通成员首次来源，保留全局管理的独立职责',()=>{
    expect(api.projectInviteProviders(member)).toEqual(['wechat'])
    for(const value of [{...member,bound:true,boundProviders:['wechat' as const]},{...member,status:'DISABLED' as const},{...member,role:'PROJECT_MANAGER' as const},{...member,preferredProvider:undefined}])expect(api.projectInviteProviders(value)).toEqual([])
    const page=readFileSync(new URL('../src/pages/ProjectMembersPage.vue',import.meta.url),'utf8')
    expect(page).toContain('v-if="projectInviteProviders(person).length"');expect(page).toContain('!availableSources.value.includes(inviteSource.value)');expect(page).toContain('已绑定成员新增身份来源须由人员管理员')
  })
  it('成员添加拒绝空值、重复及超过100人，不发出无效写请求',async()=>{
    const fetch=sequence({items:[],version:4})
    for(const ids of [[],['same','same'],Array.from({length:101},(_,i)=>String(i))])await expect(api.addProjectMembers(detail.id,ids,3,actor)).rejects.toMatchObject({code:'MEMBER_SELECTION_INVALID'})
    expect(fetch).not.toHaveBeenCalled()
    await api.addProjectMembers(detail.id,Array.from({length:100},(_,i)=>String(i)),3,actor)
    expect(fetch).toHaveBeenCalledTimes(1);expect(api.projectMemberLimit).toBe(100)
  })
  it('经理和成员候选使用限定端点，不调用全局人员目录',async()=>{
    const fetch=sequence(paged([{id:'manager',displayName:'经理',role:'PROJECT_MANAGER',bound:true}]),paged([member]))
    await api.getManagerCandidates(' 经理 ',2);await api.getMemberCandidates('id/&',' 成员 ',3)
    expect(String(fetch.mock.calls[0]?.[0])).toContain('/api/v1/project-manager-candidates?')
    expect(String(fetch.mock.calls[1]?.[0])).toContain('/api/v1/projects/id%2F%26/member-candidates?')
    expect(fetch.mock.calls.some(call=>String(call[0]).includes('/admin/users'))).toBe(false)
  })
  it('工程部负责人可作为合格经理候选',async()=>{
    const fetch=sequence(paged([{id:'lead',displayName:'工程部负责人',role:'ENGINEERING_LEAD',bound:true}]))
    const list=await api.getManagerCandidates()
    expect(list.items[0]?.role).toBe('ENGINEERING_LEAD');expect(fetch).toHaveBeenCalledTimes(1)
  })
  it.each([{role:'ADMIN',bound:true},{role:'PROJECT_MANAGER',bound:false},{role:'ENGINEERING_LEAD',bound:false}])('经理池拒绝非合格角色或未绑定人员',async bad=>{
    sequence(paged([{id:'bad',displayName:'错误候选',...bad}]));await expect(api.getManagerCandidates()).rejects.toMatchObject({code:'INVALID_RESPONSE'})
  })
  it('成员池可接受未绑定业务人员，但拒绝管理角色',async()=>{
    sequence(paged([member]),paged([{...member,role:'ADMIN'}]))
    expect((await api.getMemberCandidates(detail.id)).items[0]?.bound).toBe(false)
    await expect(api.getMemberCandidates(detail.id)).rejects.toMatchObject({code:'INVALID_RESPONSE'})
  })
  it('成员多选添加、移除和外部创建都携带项目版本与CSRF',async()=>{
    const fetch=sequence({items:[member],version:4},{items:[],version:5},{member,version:6,invitation})
    await api.addProjectMembers(detail.id,['one','two'],3,actor);await api.removeProjectMember(detail.id,'user/&',4,actor)
    const result=await api.createExternalMember(detail.id,{displayName:'外部夹具',role:'CUSTOMER',preferredProvider:'wechat',expiresInMinutes:60},5,actor)
    expect(JSON.parse(fetch.mock.calls[0]?.[1].body)).toEqual({userIds:['one','two'],expectedVersion:3})
    expect(fetch.mock.calls[1]?.[0]).toBe('/api/v1/projects/project-id/members/user%2F%26?expectedVersion=4&confirm=true')
    expect(JSON.parse(fetch.mock.calls[2]?.[1].body)).toMatchObject({role:'CUSTOMER',expectedVersion:5,preferredProvider:'wechat'})
    expect(result.invitation.verificationCode).toBe('123456');expect(result.member).not.toHaveProperty('phone')
    expect(fetch.mock.calls.every(call=>new Headers(call[1].headers).get('X-CSRF-Token')===actor.csrfToken)).toBe(true)
  })
  it('项目邀请明文仅内存，历史摘要剥离附加凭证，撤销用独立scope',async()=>{
    const storage={setItem:vi.fn()};vi.stubGlobal('localStorage',storage);vi.stubGlobal('sessionStorage',storage)
    const fetch=sequence(invitation,{items:[{...invitation,status:'PENDING',createdAt:'2026-12-07'}]},response(null,204))
    const value=await api.issueProjectInvite(detail.id,member.id,'wechat',60,3,actor)
    const records=await api.getProjectInvites(detail.id,member.id);await api.revokeProjectInvite(detail.id,value.id,3,actor)
    expect(records[0]).not.toHaveProperty('token');expect(records[0]).not.toHaveProperty('verificationCode');expect(storage.setItem).not.toHaveBeenCalled()
    expect(fetch.mock.calls[0]?.[0]).toBe('/api/v1/projects/project-id/members/member-id/invites');expect(fetch.mock.calls[2]?.[0]).toBe('/api/v1/projects/project-id/invites/invite-id/revoke')
    expect(JSON.parse(fetch.mock.calls[0]?.[1].body)).toEqual({provider:'wechat',expiresInMinutes:60,expectedVersion:3})
    expect(fetch.mock.calls.every(call=>!String(call[0]).includes(invitation.verificationCode))).toBe(true)
  })
})

describe('项目工作区并发和明文生命周期',()=>{
  it('服务端拒绝跨项目或已绑定人员scope冲突时清除旧邀请及项目敏感数据',async()=>{
    sequence(actor,detail,{items:[member],version:3},actor,response({code:'PROJECT_INVITE_REQUIRES_GLOBAL_MANAGEMENT',message:'请由人员管理员核验处理'},409))
    const model=useProjectWorkspace(detail.id,true);await model.load();model.issuedInvite.value=invitation as never
    expect(await model.mutate('manageMembers',async(value,session)=>{model.issuedInvite.value=await api.issueProjectInvite(value.id,member.id,'wechat',60,value.version,session)})).toBe(false)
    expect(model.error.value?.code).toBe('PROJECT_INVITE_REQUIRES_GLOBAL_MANAGEMENT');expect(model.issuedInvite.value).toBeNull();expect(model.project.value).toBeNull();expect(model.members.value).toEqual([])
  })
  it.each([401,403,409])('写入%d清空旧项目、成员、联系人及明文',async status=>{
    sequence(actor,detail,{items:[member],version:3},actor,response({code:'CHANGED',message:'发生变化'},status))
    const model=useProjectWorkspace(detail.id,true);await model.load();model.issuedInvite.value=invitation as never
    expect(await model.mutate('manageMembers',async(value,session)=>{await api.addProjectMembers(value.id,['new'],value.version,session)})).toBe(false)
    expect(model.project.value).toBeNull();expect(model.members.value).toEqual([]);expect(model.issuedInvite.value).toBeNull();expect(model.error.value?.status).toBe(status)
  })
  it('成员与详情版本不一致不显示混合快照',async()=>{
    sequence(actor,detail,{items:[member],version:4});const model=useProjectWorkspace(detail.id,true);await model.load()
    expect(model.error.value?.status).toBe(409);expect(model.project.value).toBeNull();expect(model.members.value).toEqual([])
  })
  it('旧能力不允许写入，登录身份变化同样拒绝',async()=>{
    sequence(actor,detail,actor);const model=useProjectWorkspace(detail.id);await model.load()
    const operation=vi.fn();expect(await model.mutate('editBase',operation)).toBe(false);expect(operation).not.toHaveBeenCalled();expect(model.project.value).toBeNull()
    sequence(actor,detail,{...actor,userId:'different'});await model.load();expect(await model.mutate('manageMembers',operation)).toBe(false);expect(model.error.value?.status).toBe(401);expect(operation).not.toHaveBeenCalled()
  })
  it('离开页面后迟到的邀请签发结果仍清除，不恢复明文',async()=>{
    sequence(actor,detail,actor);const model=useProjectWorkspace(detail.id);await model.load()
    let finish=()=>{},started=()=>{}
    const waiting=new Promise<void>(resolve=>{finish=resolve}),entered=new Promise<void>(resolve=>{started=resolve})
    const running=model.mutate('manageMembers',async()=>{started();await waiting;model.issuedInvite.value=invitation as never})
    await entered;model.dispose();finish();expect(await running).toBe(false);expect(model.issuedInvite.value).toBeNull();expect(model.project.value).toBeNull()
  })
  it('显式重新加载先清旧敏感数据，网络失败不会回退演示数据',async()=>{
    const fetch=sequence(actor,detail,actor);const model=useProjectWorkspace(detail.id);await model.load();model.issuedInvite.value=invitation as never
    fetch.mockRejectedValueOnce(new TypeError('offline'));await model.load();expect(model.project.value).toBeNull();expect(model.issuedInvite.value).toBeNull();expect(model.error.value?.code).toBe('NETWORK_ERROR')
  })
})

const catalog:RegionCatalog={dataVersion:'fixture-v2',sourceDate:'2026-02-20',coverage:'仅用于测试的离线目录',provinces:[
  {code:'110000',name:'直辖市夹具',level:'PROVINCE',children:[{code:'110101',name:'直属区夹具',level:'DISTRICT',children:[]}]},
  {code:'440000',name:'省夹具',level:'PROVINCE',children:[{code:'441900',name:'无区市夹具',level:'CITY',children:[]},{code:'440100',name:'普通市夹具',level:'CITY',children:[{code:'440101',name:'区夹具',level:'DISTRICT',children:[]}]}]}
]}
describe('离线地区树与快照',()=>{
  it('读取带版本的树，保留覆盖说明而不请求公网区划',async()=>{
    const fetch=sequence(catalog);const data=await getRegions();expect(fetch.mock.calls[0]?.[0]).toBe('/api/v1/regions');expect(data.dataVersion).toBe('fixture-v2');expect(data.coverage).toBe(catalog.coverage)
  })
  it('直辖市直达区县、无区市不伪造缺层',()=>{
    const direct=changeProvince(catalog,'110000');const district=changeDistrict(direct,catalog.provinces[0]!.children[0]);expect(district.cityCode).toBeUndefined();expect(district.manualCity).toBe(false)
    const province=changeProvince(catalog,'440000'),city=changeCity(province,catalog.provinces[1]!.children[0]);expect(city.districtCode).toBeUndefined();expect(city.manualDistrict).toBe(false)
  })
  it('变更省、市清空下级；手填保留明确标记与空编码',()=>{
    const previous={...region,cityCode:'440100',cityName:'旧市',districtCode:'440101',districtName:'旧区'}
    const province=changeProvince(catalog,'440000');expect(province.cityCode).toBeUndefined();expect(province.districtName).toBeUndefined()
    const city=changeCity(previous,undefined,true);expect(city.cityCode).toBeUndefined();expect(city.districtCode).toBeUndefined();expect(city.manualCity).toBe(true);expect(city.manualDistrict).toBe(true)
    const district=changeDistrict(previous,undefined,true);expect(district.districtCode).toBeUndefined();expect(district.manualDistrict).toBe(true)
    expect(emptyRegion('v').dataVersion).toBe('v')
  })
  it('地区非法响应失败关闭',async()=>{sequence({...catalog,coverage:{} });await expect(getRegions()).rejects.toMatchObject({code:'INVALID_RESPONSE'})})
})

describe('正式项目页面接入与可访问状态',()=>{
  it('表单创建后进入项目首页，旧快照编辑显式保留与人工补录标识',()=>{
    const form=readFileSync(new URL('../src/pages/ProjectFormPage.vue',import.meta.url),'utf8')
    expect(form).toContain('projectEditPayload(input,replaceRegion.value)');expect(form).toContain('人工补录');expect(form).toContain("router.replace({path:'/projects/'+encodeURIComponent(data.id)")
  })
  it('接通P3统计入口，售后仍不展示假计数或伪造钻取',()=>{
    const page=readFileSync(new URL('../src/pages/ProjectHomePage.vue',import.meta.url),'utf8')
    expect(page).toContain('ProjectBusinessPanel');const panel=readFileSync(new URL('../src/components/ProjectBusinessPanel.vue',import.meta.url),'utf8');expect(panel).toContain('尚未接通');expect(panel).toContain('aria-disabled="true"');expect(panel).not.toMatch(/count\s*\|\|\s*0|fake|demo|mock/i)
    expect(readFileSync(new URL('../src/pages/ProjectTransferPage.vue',import.meta.url),'utf8')).toContain('coverageMessage');expect(api.transferCoverageMessage({...detail.transferCoverage,integratedModules:['rectifications','todos'],pendingModules:['aftersales']})).toContain('售后事项尚未接通，不能视为完整业务交接')
  })
  it('成员页面保留独立邀请渠道、按capability开放，路径和URL不保存明文',()=>{
    const page=readFileSync(new URL('../src/pages/ProjectMembersPage.vue',import.meta.url),'utf8')
    expect(page).toContain('project.capabilities.manageMembers');expect(page).toContain('type="checkbox"');expect(page).not.toContain('/admin/users');expect(page).not.toMatch(/localStorage|sessionStorage|query:\s*\{\s*token/)
    const credentials=readFileSync(new URL('../src/components/ProjectInviteCredentials.vue',import.meta.url),'utf8')
    expect(credentials).toContain('六位验证码');expect(credentials).toContain('一键复制邀请链接+验证码');expect(credentials).not.toContain('只复制链接');expect(credentials).not.toContain('token=')
  })
})
