import { ref } from 'vue'
import { ApiError, asApiError, requestJson } from './api'
import { requireProjectSession } from './projects'
import type { Page, ProjectSession } from './projects'
import { associable, parseFile } from './fileUploads'
import type { FileView } from './fileUploads'
export const rectificationStates={PENDING:'待整改',REVIEW:'待人工审核',REWORK:'已驳回，待返工',CLOSED:'已核销'} as const
export type RectificationState=keyof typeof rectificationStates
export type BusinessFilter='all'|'open'|'review'|'done'
export interface Rectification {id:string;projectId:string;projectName?:string;title:string;area:string;requirement:string;dueDate?:string;status:RectificationState;responsibleId:string;initiatorId:string;version:number;createdAt:string;updatedAt:string;latestSubmissionId?:string;beforePhotoCount:number;afterPhotoCount:number;capabilities:{canSubmit:boolean;canReview:boolean}}
export interface RectificationDetail extends Rectification {beforeFiles:FileView[];submissions:{id:string;attemptNumber:number;submittedBy:string;createdAt:string;afterFiles:FileView[]}[];reviews:{id:string;submissionId:string;reviewerId:string;decision:'APPROVE'|'REJECT';note?:string;createdAt:string}[]}
export interface HiddenRecord {id:string;projectId:string;uploaderId:string;area?:string;description:string;capturedAt?:string;version:number;createdAt:string;updatedAt:string;files:FileView[];capabilities:{canEdit:boolean}}
export interface HiddenDetail extends HiddenRecord {versions:{id:string;actorId:string;version:number;area?:string;description:string;createdAt:string}[]}
export interface ProjectStatistics {rectifications:{total:number;open:number;review:number;closed:number};hidden:{photos:number};aftersales:{available:false}|{available:true;total:number;pending:number;open:number;review:number;closed:number}}
export interface Todo {id:string;projectId:string;projectName:string;resourceType:string;resourceId:string;title:string;kind:'WORK'|'REVIEW';status:'PENDING'|'DONE';version:number;createdAt:string;updatedAt:string}
export const object=(v:unknown):v is Record<string,unknown>=>!!v&&typeof v==='object'&&!Array.isArray(v)
const text=(v:unknown):v is string=>typeof v==='string'
const integer=(v:unknown):v is number=>typeof v==='number'&&Number.isSafeInteger(v)&&v>=0
function invalid():never{throw new ApiError('INVALID_RESPONSE','业务服务返回格式不正确，请重新获取。')}
function optional(v:unknown):string|undefined{if(v==null)return undefined;if(!text(v))invalid();return v}
function required(v:Record<string,unknown>,keys:string[]){for(const key of keys)if(!text(v[key]))invalid()}
function version(v:Record<string,unknown>){if(!integer(v.version)||v.version<1)invalid()}
export function parseRectification(v:unknown):Rectification {
  if(!object(v)||!object(v.capabilities)||typeof v.capabilities.canSubmit!=='boolean'||typeof v.capabilities.canReview!=='boolean'||!text(v.status)||!Object.hasOwn(rectificationStates,v.status)||!integer(v.beforePhotoCount)||!integer(v.afterPhotoCount))invalid()
  required(v,['id','projectId','title','area','requirement','responsibleId','initiatorId','createdAt','updatedAt']);version(v)
  return {id:v.id as string,projectId:v.projectId as string,projectName:optional(v.projectName),title:v.title as string,area:v.area as string,requirement:v.requirement as string,dueDate:optional(v.dueDate),status:v.status as RectificationState,responsibleId:v.responsibleId as string,initiatorId:v.initiatorId as string,version:v.version as number,createdAt:v.createdAt as string,updatedAt:v.updatedAt as string,latestSubmissionId:optional(v.latestSubmissionId),beforePhotoCount:v.beforePhotoCount,afterPhotoCount:v.afterPhotoCount,capabilities:{canSubmit:v.capabilities.canSubmit,canReview:v.capabilities.canReview}}
}
export function parseRectificationDetail(v:unknown):RectificationDetail{
  const base=parseRectification(v);if(!object(v)||!Array.isArray(v.beforeFiles)||!Array.isArray(v.submissions)||!Array.isArray(v.reviews))invalid()
  const submissions=v.submissions.map(value=>{if(!object(value)||!integer(value.attemptNumber)||value.attemptNumber<1||!Array.isArray(value.afterFiles))invalid();required(value,['id','submittedBy','createdAt']);return {id:value.id as string,attemptNumber:value.attemptNumber,submittedBy:value.submittedBy as string,createdAt:value.createdAt as string,afterFiles:value.afterFiles.map(parseFile)}})
  const reviews=v.reviews.map(value=>{if(!object(value)||!['APPROVE','REJECT'].includes(String(value.decision)))invalid();required(value,['id','submissionId','reviewerId','createdAt']);return {id:value.id as string,submissionId:value.submissionId as string,reviewerId:value.reviewerId as string,decision:value.decision as 'APPROVE'|'REJECT',note:optional(value.note),createdAt:value.createdAt as string}})
  return {...base,beforeFiles:v.beforeFiles.map(parseFile),submissions,reviews}
}
export function parseHidden(v:unknown):HiddenRecord{
  if(!object(v)||!Array.isArray(v.files)||!object(v.capabilities)||typeof v.capabilities.canEdit!=='boolean')invalid();required(v,['id','projectId','uploaderId','description','createdAt','updatedAt']);version(v)
  return {id:v.id as string,projectId:v.projectId as string,uploaderId:v.uploaderId as string,description:v.description as string,area:optional(v.area),capturedAt:optional(v.capturedAt),version:v.version as number,createdAt:v.createdAt as string,updatedAt:v.updatedAt as string,files:v.files.map(parseFile),capabilities:{canEdit:v.capabilities.canEdit}}
}
export function parseHiddenDetail(v:unknown):HiddenDetail{
  const base=parseHidden(v);if(!object(v)||!Array.isArray(v.versions))invalid();return {...base,versions:v.versions.map(value=>{if(!object(value))invalid();required(value,['id','actorId','description','createdAt']);version(value);return {id:value.id as string,actorId:value.actorId as string,description:value.description as string,area:optional(value.area),version:value.version as number,createdAt:value.createdAt as string}})}
}
function paged<T>(v:unknown,parse:(value:unknown)=>T):Page<T>{if(!object(v)||!Array.isArray(v.items)||!integer(v.total)||!integer(v.page)||v.page<1||!integer(v.pageSize)||v.pageSize<1||v.pageSize>100)invalid();return {items:v.items.map(parse),total:v.total,page:v.page,pageSize:v.pageSize}}
export function parseStatistics(v:unknown):ProjectStatistics{
  if(!object(v)||!object(v.rectifications)||!object(v.hidden)||!object(v.aftersales)||typeof v.aftersales.available!=='boolean')invalid()
  const r=v.rectifications;for(const key of ['total','open','review','closed'])if(!integer(r[key]))invalid();if(!integer(v.hidden.photos)||Number(r.open)+Number(r.closed)!==r.total||Number(r.review)>Number(r.open))invalid()
  let aftersales:ProjectStatistics['aftersales']={available:false};if(v.aftersales.available){const a=v.aftersales;for(const key of ['total','pending','open','review','closed'])if(!integer(a[key]))invalid();if(Number(a.pending)+Number(a.review)!==a.open||Number(a.open)+Number(a.closed)!==a.total)invalid();aftersales={available:true,total:a.total as number,pending:a.pending as number,open:a.open as number,review:a.review as number,closed:a.closed as number}}
  return {rectifications:{total:r.total as number,open:r.open as number,review:r.review as number,closed:r.closed as number},hidden:{photos:v.hidden.photos},aftersales}
}
const projectPath=(id:string)=>'/api/v1/projects/'+encodeURIComponent(id)
const params=(q:string,page:number)=>new URLSearchParams({q:q.trim(),page:String(page),pageSize:'20'})
const json=(method:string,body:unknown,actor:ProjectSession)=>({method,headers:{'Content-Type':'application/json','X-CSRF-Token':actor.csrfToken},body:JSON.stringify(body)})
export function operationKey(){if(!crypto?.getRandomValues)throw new ApiError('SECURE_CONTEXT_REQUIRED','浏览器缺少安全随机数能力。');return crypto.randomUUID?.()||Array.from(crypto.getRandomValues(new Uint8Array(24)),n=>n.toString(16).padStart(2,'0')).join('')}
export function readyFileIds(files:FileView[]):string[]{if(files.length<1||files.length>20||files.some(file=>!associable(file))||new Set(files.map(file=>file.id)).size!==files.length)throw new ApiError('PHOTOS_NOT_READY','请选择1至20张已确认 NAS 持久化且不重复的照片。');return files.map(file=>file.id)}
export const listRectifications=async(projectId:string,q='',filter:BusinessFilter='all',page=1)=>{const query=params(q,page);query.set('filter',filter);return paged(await requestJson(projectPath(projectId)+'/rectifications?'+query),parseRectification)}
export const getRectification=async(id:string)=>parseRectificationDetail(await requestJson('/api/v1/rectifications/'+encodeURIComponent(id)))
export async function createRectification(projectId:string,input:{title:string;area:string;requirement:string;dueDate?:string;responsibleId?:string},files:FileView[],idempotencyKey:string,actor:ProjectSession){return parseRectificationDetail(await requestJson(projectPath(projectId)+'/rectifications',json('POST',{...input,beforeFileIds:readyFileIds(files),idempotencyKey},actor)))}
export async function submitRectification(item:Rectification,files:FileView[],idempotencyKey:string,actor:ProjectSession){return parseRectificationDetail(await requestJson('/api/v1/rectifications/'+encodeURIComponent(item.id)+'/submissions',json('POST',{afterFileIds:readyFileIds(files),expectedVersion:item.version,idempotencyKey},actor)))}
export async function reviewRectification(item:Rectification,decision:'APPROVE'|'REJECT',note:string,idempotencyKey:string,actor:ProjectSession){if(!item.latestSubmissionId||(decision==='REJECT'&&!note.trim()))throw new ApiError('REVIEW_REQUIRED','请核对最新提交；驳回必须填写原因。');return parseRectificationDetail(await requestJson('/api/v1/rectifications/'+encodeURIComponent(item.id)+'/reviews',json('POST',{submissionId:item.latestSubmissionId,decision,note:note.trim()||undefined,expectedVersion:item.version,idempotencyKey},actor)))}
export const listReviewCenter=async(q='',page=1)=>paged(await requestJson('/api/v1/rectification-review-center?'+params(q,page)),parseRectification)
export const listHidden=async(projectId:string,q='',page=1)=>paged(await requestJson(projectPath(projectId)+'/hidden-records?'+params(q,page)),parseHidden)
export const getHidden=async(id:string)=>parseHiddenDetail(await requestJson('/api/v1/hidden-records/'+encodeURIComponent(id)))
export async function createHidden(projectId:string,input:{area?:string;description:string;capturedAt?:string},files:FileView[],idempotencyKey:string,actor:ProjectSession){const result=await requestJson(projectPath(projectId)+'/hidden-records',json('POST',{...input,fileIds:readyFileIds(files),idempotencyKey},actor));if(!object(result)||!Array.isArray(result.items))invalid();return result.items.map(parseHiddenDetail)}
export const updateHidden=async(item:HiddenRecord,area:string,description:string,actor:ProjectSession)=>parseHiddenDetail(await requestJson('/api/v1/hidden-records/'+encodeURIComponent(item.id),json('PATCH',{area:area.trim()||undefined,description:description.trim(),expectedVersion:item.version},actor)))
export const getStatistics=async(projectId:string)=>parseStatistics(await requestJson(projectPath(projectId)+'/statistics'))
export async function listTodos(status:'PENDING'|'DONE'|'ALL',page=1){const query=new URLSearchParams({status,page:String(page),pageSize:'20'});return paged(await requestJson('/api/v1/todos?'+query),v=>{if(!object(v)||!['WORK','REVIEW'].includes(String(v.kind))||!['PENDING','DONE'].includes(String(v.status)))invalid();required(v,['id','projectId','projectName','resourceType','resourceId','title','createdAt','updatedAt']);version(v);return {...v} as unknown as Todo})}
export function useBusinessResource<T>(loader:()=>Promise<T>,sessionLoader:()=>Promise<ProjectSession>=requireProjectSession){
  const session=ref<ProjectSession|null>(null),data=ref<T|null>(null),loading=ref(false),saving=ref(false),error=ref<ApiError|null>(null);let generation=0,disposed=false
  function clear(){data.value=null;session.value=null}
  function failed(failure:unknown){error.value=asApiError(failure);if([401,403,409].includes(error.value.status||0)){generation++;clear()}}
  async function load(){if(saving.value||disposed)return;const current=++generation;clear();loading.value=true;error.value=null;try{const actor=await sessionLoader(),value=await loader();if(current===generation&&!disposed){session.value=actor;data.value=value as typeof data.value}}catch(failure){if(current===generation)failed(failure)}finally{if(!disposed)loading.value=false}}
  async function mutate(operation:(value:T,actor:ProjectSession)=>Promise<T|void>){if(!data.value||saving.value||loading.value||disposed)return false;const current=generation;saving.value=true;error.value=null;try{const actor=await sessionLoader();if(actor.userId!==session.value?.userId)throw new ApiError('IDENTITY_CHANGED','登录身份已变化，请重新获取。',undefined,401);const value=await operation(data.value as T,actor);if(current!==generation||disposed){clear();return false}session.value=actor;if(value)data.value=value as typeof data.value;return true}catch(failure){failed(failure);return false}finally{if(disposed)clear();saving.value=false}}
  function dispose(){disposed=true;generation++;clear()}
  return {session,data,loading,saving,error,load,mutate,failed,dispose}
}
export function listQuery(value:Record<string,unknown>){return {q:typeof value.q==='string'?value.q.slice(0,100):'',page:typeof value.page==='string'&&/^\d+$/.test(value.page)&&Number(value.page)>=1&&Number(value.page)<=100000?Number(value.page):1,filter:['all','open','review','done'].includes(String(value.filter))?value.filter as BusinessFilter:'all'}}
export function businessReturn(value:unknown,projectId:string,hidden=false):string{const fallback='/projects/'+encodeURIComponent(projectId)+'/'+(hidden?'hidden-records':'rectifications');if(typeof value!=='string'||value.length>2500||value.includes('#')||value.includes('\\'))return fallback;const path=value.split('?')[0];return [fallback,'/rectification-review-center','/todos'].includes(path||'')?value:fallback}
