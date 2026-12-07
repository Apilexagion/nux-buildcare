import { ApiError,requestJson } from './api'
import type { Page,ProjectSession } from './projects'
import { object } from './business'
import { associable } from './fileUploads'
import type { FileView } from './fileUploads'
export const dataKinds={project:'项目',person:'人员',rectification:'整改',aftersale:'售后',hidden:'隐蔽照片'} as const
export type DataKind=keyof typeof dataKinds
export type JsonValue=null|string|number|boolean|JsonValue[]|{[key:string]:JsonValue}
export type DataRow=Record<string,JsonValue>
export interface SuperItem {kind:DataKind;id:string;version:number;record:DataRow}
export interface Danger {expectedVersion:number;confirm:boolean;reason:string;idempotencyKey:string}
export interface RectificationRevision {title:string;area:string;requirement:string;dueDate?:string;beforeFileIds?:string[];afterFileIds?:string[]}
export interface AftersaleRevision {title:string;area:string;description:string;cause?:string;method?:string;result?:string;beforeFileIds?:string[];afterFileIds?:string[]}
export interface HiddenRevision {area?:string;description:string;fileId?:string}
const text=(v:unknown):v is string=>typeof v==='string'
function invalid():never{throw new ApiError('INVALID_RESPONSE','数据管理返回格式不正确，请重新获取。')}
export function dataKind(v:unknown):DataKind{if(typeof v!=='string'||!Object.hasOwn(dataKinds,v))throw new ApiError('DATA_KIND_INVALID','请选择有效的数据类型。');return v as DataKind}
export function snapshot(value:unknown,depth=0):JsonValue{if(depth>30)invalid();if(value===null||typeof value==='string'||typeof value==='boolean')return value;if(typeof value==='number'&&Number.isFinite(value))return value;if(Array.isArray(value))return value.map(v=>snapshot(v,depth+1));if(object(value))return Object.fromEntries(Object.entries(value).filter(([key])=>!/(?:password|secret|token|verification|external_id|csrf|authorization|cookie)/i.test(key)).map(([key,v])=>[key,snapshot(v,depth+1)]));invalid()}
function row(v:unknown):DataRow{if(!object(v))invalid();return snapshot(v) as DataRow}
export function parseSuperItem(v:unknown):SuperItem{if(!object(v)||!text(v.id)||typeof v.version!=='number'||!Number.isSafeInteger(v.version)||v.version<1||!object(v.record)||!object(v.record.record))invalid();return {kind:dataKind(v.kind),id:v.id,version:v.version,record:row(v.record)}}
function page(v:unknown):Page<DataRow>{if(!object(v)||!Array.isArray(v.items)||!Number.isSafeInteger(v.total)||Number(v.total)<0||!Number.isSafeInteger(v.page)||Number(v.page)<1||!Number.isSafeInteger(v.pageSize)||Number(v.pageSize)<1||Number(v.pageSize)>100)invalid();return {items:v.items.map(row),total:Number(v.total),page:Number(v.page),pageSize:Number(v.pageSize)}}
const query=(kind:string,q:string,p:number)=>new URLSearchParams({...kind?{kind}:{},...q?{q:q.trim()}:{},page:String(p),pageSize:'20'})
const target=(kind:DataKind,id:string)=>'/api/v1/admin/data/'+kind+'/'+encodeURIComponent(id)
export const listSuperData=async(kind:DataKind,q='',p=1)=>page(await requestJson('/api/v1/admin/data?'+query(kind,q,p)))
export const getSuperData=async(kind:DataKind,id:string)=>parseSuperItem(await requestJson(target(kind,id)))
export const getRevisions=async(kind:DataKind,id:string,p=1)=>page(await requestJson(target(kind,id)+'/revisions?'+query('','',p)))
export const listDeleted=async(kind:DataKind|'',p=1)=>page(await requestJson('/api/v1/admin/deleted-records?'+query(kind,'',p)))
export const getDeleted=async(id:string)=>row(await requestJson('/api/v1/admin/deleted-records/'+encodeURIComponent(id)))
function checkedDanger(danger:Danger,s:ProjectSession){if(s.role!=='SUPER_ADMIN')throw new ApiError('SUPER_REQUIRED','仅超级管理员可执行数据修订及逻辑删除。',undefined,403);if(!danger.confirm||!danger.reason.trim()||danger.reason.trim().length>500||!Number.isSafeInteger(danger.expectedVersion)||danger.expectedVersion<1||!danger.idempotencyKey)throw new ApiError('DANGER_CONFIRM_REQUIRED','请填写500字以内理由、核对当前版本并明确确认。');return {...danger,confirm:true,reason:danger.reason.trim()}}
function json(method:string,body:unknown,s:ProjectSession){return {method,headers:{'Content-Type':'application/json','X-CSRF-Token':s.csrfToken},body:JSON.stringify(body)}}
export function evidenceIds(retained:string[],added:FileView[]){const ids=[...retained,...added.map(f=>f.id)];if(added.some(f=>!associable(f))||ids.length<1||ids.length>20||ids.some(id=>!id)||new Set(ids).size!==ids.length)throw new ApiError('EVIDENCE_INVALID','修订证据须保留或新增1至20张唯一且安全就绪的照片。');return ids}
export async function reviseSuperData(kind:'rectification',id:string,input:RectificationRevision,danger:Danger,s:ProjectSession):Promise<SuperItem>
export async function reviseSuperData(kind:'aftersale',id:string,input:AftersaleRevision,danger:Danger,s:ProjectSession):Promise<SuperItem>
export async function reviseSuperData(kind:'hidden',id:string,input:HiddenRevision,danger:Danger,s:ProjectSession):Promise<SuperItem>
export async function reviseSuperData(kind:'rectification'|'aftersale'|'hidden',id:string,input:RectificationRevision|AftersaleRevision|HiddenRevision,danger:Danger,s:ProjectSession){const control=checkedDanger(danger,s);let body:Record<string,unknown>;if(kind==='rectification'){const i=input as RectificationRevision;body={title:i.title,area:i.area,requirement:i.requirement,dueDate:i.dueDate,beforeFileIds:i.beforeFileIds,afterFileIds:i.afterFileIds}}else if(kind==='aftersale'){const i=input as AftersaleRevision;body={title:i.title,area:i.area,description:i.description,cause:i.cause,method:i.method,result:i.result,beforeFileIds:i.beforeFileIds,afterFileIds:i.afterFileIds}}else {const i=input as HiddenRevision;body={area:i.area,description:i.description,fileId:i.fileId}}return parseSuperItem(await requestJson(target(kind,id),json('PATCH',{...body,...control},s)))}
export async function deleteSuperData(kind:DataKind,id:string,danger:Danger,s:ProjectSession){const control=checkedDanger(danger,s),v=await requestJson(target(kind,id),json('DELETE',control,s));if(!object(v)||v.deleted!==true||v.kind!==kind||v.id!==id||!text(v.archiveId)||!object(v.effects))invalid();return {archiveId:v.archiveId,kind,id,deleted:true,effects:row(v.effects)}}
export function recordOf(item:SuperItem):DataRow{return item.record.record as DataRow}
export function recordIds(v:JsonValue|undefined):string[]{if(v==null)return [];if(typeof v==='string'){try{return recordIds(JSON.parse(v))}catch{invalid()}}if(!Array.isArray(v)||!v.every(text))invalid();return [...v] as string[]}
export function textValue(v:JsonValue|undefined){return typeof v==='string'?v:''}
export function originalPage(kind:DataKind,id:string,edit=false){return kind==='project'?'/projects/'+encodeURIComponent(id)+(edit?'/edit':''):kind==='person'?'/admin/users/'+encodeURIComponent(id):kind==='rectification'?'/rectifications/'+encodeURIComponent(id):kind==='aftersale'?'/aftersales/'+encodeURIComponent(id):'/hidden-records/'+encodeURIComponent(id)}
export function superListQuery(v:Record<string,unknown>,deleted=false){const kind=typeof v.kind==='string'&&Object.hasOwn(dataKinds,v.kind)?v.kind as DataKind:deleted?'':'project';return {kind,q:typeof v.q==='string'?v.q.slice(0,100):'',page:typeof v.page==='string'&&/^\d+$/.test(v.page)&&Number(v.page)>0&&Number(v.page)<=100000?Number(v.page):1}}
