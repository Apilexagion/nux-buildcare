import { ApiError,requestJson } from './api'
import { object } from './business'
import type { Page,ProjectSession } from './projects'

export const storageStates={RECEIVING:'接收分片中',TEMP_READY:'本地暂存就绪',UPLOADING:'上传微盘中',VERIFYING:'核验微盘中',WEDRIVE_READY:'微盘就绪',ARCHIVING:'归档处理中',NAS_VERIFIED:'账本记录已校验',CLEAN_ELIGIBLE:'账本候选状态',WEDRIVE_REMOVED:'账本记录已移除',RECOVERY_REQUIRED:'结果待核实',CANCELLED:'已取消本地会话',EXPIRED:'会话已过期'} as const
export type StorageState=keyof typeof storageStates
export interface StorageOverview {logicalCapacityBytes:number;warningBytes:number;minimumCleanupBytes:number;ledgerStoredBytes:number;reservedBytes:number;warning:boolean;platformUsedBytes:number|null;platformQuotaStatus:string;nasFreeBytes:number|null;nasOnlineStatus:string;independentBackupStatus:string;p0Acceptance:string;autoCleanupEnabled:false;fileCount:number;archiveObjectCount:number;verifiedObjectCount:number;verifiedFileCount:number;archiveFailures:number;uploadFailures:number;recentEvents:{fileId:string;action:string;createdAt:string}[]}
export interface StorageFile {id:string;projectId:string;name:string;purpose:string;bytes:number;state:StorageState;storageVersion:number;archivedVariants:number;deletedProject:boolean;uploadedAt:string}
export interface StorageObject {id:string;variant:string;bytes:number;sha256:string;state:string;jobState:string;attempts:number;lastError?:string;nextAttemptAt?:string;verifiedAt?:string;location:'NOT_VERIFIED'|'NAS_NETWORK_MOUNT'}
export interface CleanupSimulation {executionEnabled:false;status:'BLOCKED'|'SIMULATION_READY';warning:boolean;requiredBytes:number;selectedBytes:number;fileIds:string[];blockers:string[];rejectedCandidates:number}
export interface StorageRetry {queuedObjects:number;fileId:string;state:'QUEUED'|'UNCHANGED';autoCleanupEnabled:false}
export interface StorageFilters {state:StorageState|'';page:number;file:string}
export interface StorageView {overview:StorageOverview;files:Page<StorageFile>;objects:StorageObject[]|null}
const str=(v:unknown):v is string=>typeof v==='string'
const num=(v:unknown):v is number=>typeof v==='number'&&Number.isSafeInteger(v)&&v>=0
const code=(v:unknown):v is string=>str(v)&&/^[A-Z0-9_]{1,64}$/.test(v)
function invalid():never{throw new ApiError('INVALID_RESPONSE','存储管理返回格式不正确，请重新获取。')}
function text(v:unknown){if(!str(v))invalid();return v}
function count(v:unknown){if(!num(v))invalid();return v}
function stateCode(v:unknown){if(!code(v))invalid();return v}
function optional(v:unknown){if(v==null)return undefined;return text(v)}
function nullableCount(v:unknown){return v==null?null:count(v)}
export function parseStorageOverview(v:unknown):StorageOverview {
  if(!object(v)||typeof v.warning!=='boolean'||v.autoCleanupEnabled!==false||!Array.isArray(v.recentEvents))invalid()
  return {logicalCapacityBytes:count(v.logicalCapacityBytes),warningBytes:count(v.warningBytes),minimumCleanupBytes:count(v.minimumCleanupBytes),ledgerStoredBytes:count(v.ledgerStoredBytes),reservedBytes:count(v.reservedBytes),warning:v.warning,platformUsedBytes:nullableCount(v.platformUsedBytes),platformQuotaStatus:stateCode(v.platformQuotaStatus),nasFreeBytes:nullableCount(v.nasFreeBytes),nasOnlineStatus:stateCode(v.nasOnlineStatus),independentBackupStatus:stateCode(v.independentBackupStatus),p0Acceptance:stateCode(v.p0Acceptance),autoCleanupEnabled:false,fileCount:count(v.fileCount),archiveObjectCount:count(v.archiveObjectCount),verifiedObjectCount:count(v.verifiedObjectCount),verifiedFileCount:count(v.verifiedFileCount),archiveFailures:count(v.archiveFailures),uploadFailures:count(v.uploadFailures),recentEvents:v.recentEvents.map(e=>{if(!object(e))invalid();return {fileId:text(e.fileId),action:stateCode(e.action),createdAt:text(e.createdAt)}})}
}
export function parseStorageFile(v:unknown):StorageFile {
  if(!object(v)||!str(v.state)||!Object.hasOwn(storageStates,v.state)||!num(v.storageVersion)||v.storageVersion<1||typeof v.deletedProject!=='boolean')invalid()
  return {id:text(v.id),projectId:text(v.projectId),name:text(v.name),purpose:stateCode(v.purpose),bytes:count(v.bytes),state:v.state as StorageState,storageVersion:v.storageVersion,archivedVariants:count(v.archivedVariants),deletedProject:v.deletedProject,uploadedAt:text(v.uploadedAt)}
}
export function parseStorageObjects(v:unknown):StorageObject[] {
  if(!Array.isArray(v))invalid();return v.map(o=>{if(!object(o)||!str(o.sha256)||!/^[a-fA-F0-9]{64}$/.test(o.sha256)||!['NOT_VERIFIED','NAS_NETWORK_MOUNT'].includes(String(o.location)))invalid();return {id:text(o.id),variant:stateCode(o.variant),bytes:count(o.bytes),sha256:o.sha256,state:stateCode(o.state),jobState:stateCode(o.jobState),attempts:count(o.attempts),lastError:o.lastError==null?undefined:stateCode(o.lastError),nextAttemptAt:optional(o.nextAttemptAt),verifiedAt:optional(o.verifiedAt),location:o.location as StorageObject['location']}})
}
function page(v:unknown):Page<StorageFile>{if(!object(v)||!Array.isArray(v.items)||!num(v.total)||!num(v.page)||v.page<1||!num(v.pageSize)||v.pageSize<1||v.pageSize>100)invalid();return {items:v.items.map(parseStorageFile),total:v.total,page:v.page,pageSize:v.pageSize}}
export function parseSimulation(v:unknown):CleanupSimulation {
  if(!object(v)||v.executionEnabled!==false||!['BLOCKED','SIMULATION_READY'].includes(String(v.status))||typeof v.warning!=='boolean'||!Array.isArray(v.fileIds)||!v.fileIds.every(str)||!Array.isArray(v.blockers)||!v.blockers.every(code))invalid()
  if((v.status==='BLOCKED')!==(v.blockers.length>0))invalid()
  return {executionEnabled:false,status:v.status as CleanupSimulation['status'],warning:v.warning,requiredBytes:count(v.requiredBytes),selectedBytes:count(v.selectedBytes),fileIds:[...v.fileIds],blockers:[...v.blockers],rejectedCandidates:count(v.rejectedCandidates)}
}
const base='/api/v1/admin/storage'
export const getStorageOverview=async()=>parseStorageOverview(await requestJson(base))
export async function listStorageFiles(state:StorageState|''='',p=1){const query=new URLSearchParams({page:String(p),pageSize:'20'});if(state)query.set('state',state);return page(await requestJson(base+'/files?'+query))}
export const getStorageObjects=async(id:string)=>parseStorageObjects(await requestJson(base+'/files/'+encodeURIComponent(id)+'/objects'))
export async function getStorageView(filters:StorageFilters):Promise<StorageView>{const [overview,files,objects]=await Promise.all([getStorageOverview(),listStorageFiles(filters.state,filters.page),filters.file?getStorageObjects(filters.file):Promise.resolve(null)]);return {overview,files,objects}}
function json(body:unknown,s:ProjectSession){if(s.role!=='SUPER_ADMIN')throw new ApiError('SUPER_REQUIRED','仅超级管理员可管理存储。',undefined,403);return {method:'POST',headers:{'Content-Type':'application/json','X-CSRF-Token':s.csrfToken},body:JSON.stringify(body)}}
export async function retryStorage(file:StorageFile,input:{confirm:boolean;reason:string;idempotencyKey:string},s:ProjectSession):Promise<StorageRetry> {
  const reason=input.reason.trim();if(file.storageVersion!==1||!input.confirm||!reason||reason.length>200||!input.idempotencyKey)throw new ApiError('STORAGE_CONFIRM_REQUIRED','请核对存储版本1，填写200字以内理由并明确确认。')
  const v=await requestJson(base+'/files/'+encodeURIComponent(file.id)+'/retry',json({expectedStorageVersion:file.storageVersion,confirm:true,reason,idempotencyKey:input.idempotencyKey},s))
  if(!object(v)||!num(v.queuedObjects)||v.fileId!==file.id||v.autoCleanupEnabled!==false||v.state!==(v.queuedObjects>0?'QUEUED':'UNCHANGED'))invalid()
  return {queuedObjects:v.queuedObjects,fileId:v.fileId as string,state:v.state as StorageRetry['state'],autoCleanupEnabled:false}
}
export async function simulateCleanup(incomingBytes:number,s:ProjectSession){if(!num(incomingBytes)||incomingBytes>52428800)throw new ApiError('STORAGE_INPUT_INVALID','待上传大小须为0至52,428,800整数个字节。');return parseSimulation(await requestJson(base+'/cleanup-simulation',json({incomingBytes},s)))}
export function storageQuery(v:Record<string,unknown>):StorageFilters{return {state:str(v.state)&&Object.hasOwn(storageStates,v.state)?v.state as StorageState:'',page:str(v.page)&&/^\d+$/.test(v.page)&&Number(v.page)>=1&&Number(v.page)<=100000?Number(v.page):1,file:str(v.file)&&/^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/.test(v.file)?v.file:''}}
export function formatBytes(v:number|null|undefined){if(v==null)return '未核实';if(v<1000)return v+' B';const divisor=v>=1e9?1e9:v>=1e6?1e6:1e3,unit=v>=1e9?'GB':v>=1e6?'MB':'kB';return new Intl.NumberFormat('zh-CN',{maximumFractionDigits:2}).format(v/divisor)+' '+unit+'（十进制）'}
export const storageBlockers:Record<string,string>={P0_REAL_ACCEPTANCE_REQUIRED:'尚未通过P0真实环境验收',NAS_ONLINE_RECHECK_REQUIRED:'缺少NAS当前在线及重新读验的证明',INDEPENDENT_RESTORE_REQUIRED:'缺少独立备份可恢复证明',OWNED_SPACE_SCOPE_REQUIRED:'缺少本项目独占空间范围证明',PLATFORM_RELEASE_PROOF_REQUIRED:'缺少平台配额真实释放证明',PLATFORM_USAGE_UNVERIFIED:'尚未核实平台当前实际用量',INSUFFICIENT_COMPLETE_FILES:'符合完整安全条件的文件不足最小批次'}
