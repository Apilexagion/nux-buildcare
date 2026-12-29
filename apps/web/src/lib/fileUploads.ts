import { ApiError } from './api'
import type { ProjectSession } from './projects'
export const PHOTO_LIMIT = 52_428_800
export const PHOTO_ACCEPT = '.jpg,.jpeg,.png,.webp,image/jpeg,image/png,image/webp'
export type UploadPurpose = 'RECTIFICATION_BEFORE' | 'RECTIFICATION_AFTER' | 'HIDDEN' | 'AFTERSALE_BEFORE' | 'AFTERSALE_AFTER'
export interface FileView { id: string; fileName: string; mediaType: string; bytes: number; sha256: string; state: string; originalUrl: string; thumbnailUrl: string | null; previewUrl: string | null }
export interface UploadView { id: string; projectId: string; fileId: string; purpose: UploadPurpose; fileName: string; mediaType: string; bytes: number; sha256: string; state: string; partBytes: number; partCount: number; uploadedParts: number[]; expiresAt: string; file?: FileView; lastError?: string }
export interface UploadSnapshot { phase: 'IDLE'|'HASHING'|'SENDING'|'WAITING'|'READY'|'PAUSED'|'ERROR'; view?: UploadView; percent: number; error?: ApiError }
const object = (value: unknown): value is Record<string, unknown> => !!value && typeof value === 'object' && !Array.isArray(value)
const text = (v: unknown): v is string => typeof v === 'string'
const integer = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v) && v >= 0
function invalid(): never { throw new ApiError('INVALID_RESPONSE', '照片服务返回格式不正确，请重新获取。') }
export function internalFileUrl(value: unknown): string { if (!text(value) || !/^\/api\/v1\/files\/[A-Za-z0-9_-]{1,100}\/content\?variant=(?:original|thumbnail|preview)$/.test(value)) invalid(); return value }
export function parseFile(value: unknown): FileView {
  if (!object(value) || !text(value.id) || !/^[A-Za-z0-9_-]{1,100}$/.test(value.id) || !text(value.fileName) || !text(value.mediaType) || !integer(value.bytes) || value.bytes < 1 || !text(value.sha256) || !/^[a-f0-9]{64}$/.test(value.sha256) || !text(value.state)) invalid()
  const base = '/api/v1/files/' + value.id + '/content?variant='
  const url = (variant: 'original' | 'thumbnail' | 'preview', optional = false): string | null => {
    const candidate = value[variant + 'Url']
    if (optional && candidate == null) return null
    if (internalFileUrl(candidate) !== base + variant) invalid()
    return candidate as string
  }
  return { id:value.id,fileName:value.fileName,mediaType:value.mediaType,bytes:value.bytes,sha256:value.sha256,state:value.state,originalUrl:url('original')!,thumbnailUrl:url('thumbnail',true),previewUrl:url('preview',true) }
}
export const associable = (file: FileView) => ['WEDRIVE_READY','ARCHIVING','NAS_VERIFIED','CLEAN_ELIGIBLE','WEDRIVE_REMOVED'].includes(file.state)
export function parseUpload(value: unknown): UploadView {
  if (!object(value) || !text(value.id) || !text(value.projectId) || !text(value.fileId) || !['RECTIFICATION_BEFORE','RECTIFICATION_AFTER','HIDDEN','AFTERSALE_BEFORE','AFTERSALE_AFTER'].includes(String(value.purpose)) || !text(value.fileName) || !text(value.mediaType) || !integer(value.bytes) || value.bytes < 1 || value.bytes > PHOTO_LIMIT || !text(value.sha256) || !/^[a-f0-9]{64}$/.test(value.sha256) || !['RECEIVING','TEMP_READY','UPLOADING','VERIFYING','WEDRIVE_READY','RECOVERY_REQUIRED','CANCELLED','EXPIRED'].includes(String(value.state)) || !integer(value.partBytes) || value.partBytes !== 2_097_152 || !integer(value.partCount) || value.partCount !== Math.ceil(value.bytes/value.partBytes) || !Array.isArray(value.uploadedParts) || !value.uploadedParts.every(n=>integer(n)&&n>=1&&n<=Number(value.partCount)) || new Set(value.uploadedParts).size!==value.uploadedParts.length || !text(value.expiresAt) || (value.lastError!=null&&!text(value.lastError))) invalid()
  const result:UploadView={id:value.id,projectId:value.projectId,fileId:value.fileId,purpose:value.purpose as UploadPurpose,fileName:value.fileName,mediaType:value.mediaType,bytes:value.bytes,sha256:value.sha256,state:value.state as string,partBytes:value.partBytes,partCount:value.partCount,uploadedParts:[...value.uploadedParts] as number[],expiresAt:value.expiresAt,file:value.file?parseFile(value.file):undefined,lastError:value.lastError as string|undefined}
  if(result.file&&(result.file.id!==result.fileId||result.file.sha256!==result.sha256||result.file.bytes!==result.bytes))invalid()
  if(result.state==='WEDRIVE_READY'&&(!result.file||!associable(result.file)))invalid()
  return result
}
export function photoMediaType(file: Pick<File,'type'|'name'|'size'>): string {
  if(file.size<=0||file.size>PHOTO_LIMIT)throw new ApiError('PHOTO_SIZE','单图须大于0且不超过50 MiB。')
  const inferred=/\.jpe?g$/i.test(file.name)?'image/jpeg':/\.png$/i.test(file.name)?'image/png':/\.webp$/i.test(file.name)?'image/webp':''
  const mime=file.type||inferred
  if(!['image/jpeg','image/png','image/webp'].includes(mime))throw new ApiError('PHOTO_TYPE','本阶段仅支持JPEG、PNG、WebP；服务端仍会核验真实图片格式。')
  return mime
}
export async function sha256(blob: Blob): Promise<string> { if(!globalThis.crypto?.subtle)throw new ApiError('SECURE_CONTEXT_REQUIRED','当前浏览器无法进行照片校验，请通过有效HTTPS或本机回环地址打开。');return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',await blob.arrayBuffer())),n=>n.toString(16).padStart(2,'0')).join('') }
async function request(path: string, actor: ProjectSession, method='GET', body?: BodyInit, signal?: AbortSignal, partHash?: string): Promise<UploadView> {
  const controller=new AbortController(),abort=()=>controller.abort();if(signal?.aborted)abort();signal?.addEventListener('abort',abort,{once:true});const timer=setTimeout(abort,30_000)
  try {
    const headers:Record<string,string>={Accept:'application/json'}
    if(method!=='GET')headers['X-CSRF-Token']=actor.csrfToken
    if(body!==undefined)headers['Content-Type']=partHash?'application/octet-stream':'application/json'
    if(partHash)headers['X-Part-SHA256']=partHash
    const response=await fetch(path,{method,headers,body,credentials:'same-origin',cache:'no-store',signal:controller.signal});let value:unknown=null;try{value=await response.json()}catch{ /* 下方失败关闭。 */ }
    if(!response.ok)throw new ApiError(object(value)&&text(value.code)?value.code:'HTTP_'+response.status,object(value)&&text(value.message)?value.message:'照片操作未完成，请先重新获取状态。',undefined,response.status)
    return parseUpload(value)
  }catch(failure){if(failure instanceof ApiError)throw failure;if(signal?.aborted)throw new ApiError('UPLOAD_PAUSED','本地传输或等待已暂停，服务端状态需重新获取。');throw new ApiError('UPLOAD_NETWORK_UNCERTAIN','网络结果不确定；请重新获取已收分片和 NAS 状态后继续，勿重复创建业务记录。')}
  finally{clearTimeout(timer);signal?.removeEventListener('abort',abort)}
}
export const getUpload = (id:string,actor:ProjectSession,signal?:AbortSignal)=>request('/api/v1/file-uploads/'+encodeURIComponent(id),actor,'GET',undefined,signal)
export const cancelUpload = (id:string,actor:ProjectSession)=>request('/api/v1/file-uploads/'+encodeURIComponent(id)+'/cancel',actor,'POST','{}')
export interface UploadTransport { get:typeof getUpload; create:(projectId:string,purpose:UploadPurpose,file:File,hash:string,actor:ProjectSession,signal:AbortSignal)=>Promise<UploadView>; part:(view:UploadView,index:number,blob:Blob,hash:string,actor:ProjectSession,signal:AbortSignal)=>Promise<UploadView>; action:(id:string,action:'complete'|'retry',actor:ProjectSession,signal:AbortSignal)=>Promise<UploadView> }
export const uploadTransport:UploadTransport={get:getUpload,create:(projectId,purpose,file,hash,actor,signal)=>request('/api/v1/projects/'+encodeURIComponent(projectId)+'/file-uploads',actor,'POST',JSON.stringify({purpose,fileName:file.name,mediaType:photoMediaType(file),bytes:file.size,sha256:hash}),signal),part:(view,index,blob,hash,actor,signal)=>request('/api/v1/file-uploads/'+encodeURIComponent(view.id)+'/parts/'+index,actor,'PUT',blob,signal,hash),action:(id,action,actor,signal)=>request('/api/v1/file-uploads/'+encodeURIComponent(id)+'/'+action,actor,'POST','{}',signal)}
export class PhotoUpload {
  private controller:AbortController|null=null
  snapshot:UploadSnapshot={phase:'IDLE',percent:0}
  constructor(readonly projectId:string,readonly purpose:UploadPurpose,private change:(value:UploadSnapshot)=>void,private transport:UploadTransport=uploadTransport,view?:UploadView,private delay=1500){if(view)this.snapshot={phase:view.state==='WEDRIVE_READY'?'READY':'PAUSED',percent:Math.round(view.uploadedParts.reduce((sum,n)=>sum+Math.min(view.partBytes,view.bytes-(n-1)*view.partBytes),0)*100/view.bytes),view}}
  pause(){this.controller?.abort()}
  private emit(value:Partial<UploadSnapshot>){this.snapshot={...this.snapshot,...value};this.change({...this.snapshot})}
  async run(file:File|undefined,actor:ProjectSession){
    if(this.controller)return
    const controller=new AbortController();this.controller=controller;const signal=controller.signal
    try {
      let view=this.snapshot.view
      this.emit({phase:'HASHING',error:undefined})
      if(view)view=await this.transport.get(view.id,actor,signal)
      if(signal.aborted)throw new ApiError('UPLOAD_PAUSED','本地传输或等待已暂停。')
      if(view&&(view.projectId!==this.projectId||view.purpose!==this.purpose))throw new ApiError('UPLOAD_SCOPE_MISMATCH','上传记录不属于当前项目与照片用途。',undefined,403)
      const partsComplete=!!view&&view.state==='RECEIVING'&&view.uploadedParts.length===view.partCount
      if(!view||(view.state==='RECEIVING'&&!partsComplete)){
        if(!file)throw new ApiError('ORIGINAL_REQUIRED','请重新选择同一原图，校验后继续缺失分片。')
        const mime=photoMediaType(file),hash=await sha256(file);if(signal.aborted)throw new ApiError('UPLOAD_PAUSED','本地传输已暂停。')
        if(view&&(view.sha256!==hash||view.bytes!==file.size||view.mediaType!==mime))throw new ApiError('ORIGINAL_MISMATCH','所选文件与上传记录不一致，请选择同一原图。')
        if(!view)view=await this.transport.create(this.projectId,this.purpose,file,hash,actor,signal)
        this.emit({view,phase:'SENDING'})
        const confirmed=new Set(view.uploadedParts),missing=Array.from({length:view.partCount},(_,i)=>i+1).filter(i=>!confirmed.has(i)),upload=view
        const progress=()=>this.emit({view:{...upload,uploadedParts:[...confirmed]},percent:Math.round([...confirmed].reduce((sum,n)=>sum+Math.min(upload.partBytes,upload.bytes-(n-1)*upload.partBytes),0)*100/upload.bytes)})
        progress();let next=0
        await Promise.all(Array.from({length:Math.min(3,missing.length)},async()=>{while(next<missing.length){if(signal.aborted)return;const n=missing[next++]!,part=file.slice((n-1)*upload.partBytes,n*upload.partBytes),hash=await sha256(part);if(signal.aborted)return;await this.transport.part(upload,n,part,hash,actor,signal);if(signal.aborted)return;confirmed.add(n);progress()}}))
        if(signal.aborted)throw new ApiError('UPLOAD_PAUSED','本地传输已暂停。')
        view=await this.transport.get(view.id,actor,signal)
      }
      if(['CANCELLED','EXPIRED'].includes(view.state))throw new ApiError('UPLOAD_ENDED','该上传已取消或过期，请重新选择照片。')
      this.emit({view,phase:'WAITING',percent:100})
      if(view.state==='RECEIVING')view=await this.transport.action(view.id,'complete',actor,signal)
      else if(view.state==='TEMP_READY')view=await this.transport.action(view.id,view.lastError?'retry':'complete',actor,signal)
      else if(view.state==='RECOVERY_REQUIRED')throw new ApiError('UPLOAD_RECOVERY_REQUIRED','服务端正在核实写入结果；请重新获取状态，不能盲目重传。')
      while(view.state==='TEMP_READY'||view.state==='UPLOADING'||view.state==='VERIFYING'){
        this.emit({view,phase:'WAITING'});await new Promise<void>((resolve,reject)=>{const done=()=>{clearTimeout(timer);signal.removeEventListener('abort',done);signal.aborted?reject(new ApiError('UPLOAD_PAUSED','本地等待已暂停；服务端任务可能继续。')):resolve()};const timer=setTimeout(done,this.delay);signal.addEventListener('abort',done,{once:true})});view=await this.transport.get(view.id,actor,signal)
      }
      this.emit({view})
      if(signal.aborted)throw new ApiError('UPLOAD_PAUSED','本地传输或等待已暂停。')
      if(view.state!=='WEDRIVE_READY'||!view.file||!associable(view.file))throw new ApiError(view.lastError||'WEDRIVE_NOT_READY','照片仍未写入公司 NAS 并校验通过，暂不能提交业务；可重新获取状态后重试。')
      this.emit({phase:'READY',percent:100})
    }catch(failure){const error=failure instanceof ApiError?failure:new ApiError('UPLOAD_ERROR','照片处理失败，请重新获取状态。');this.emit({phase:signal.aborted?'PAUSED':'ERROR',error});controller.abort()}
    finally{if(this.controller===controller)this.controller=null}
  }
}
export function clearUploadReferences(userId:string,projectId:string,purpose:UploadPurpose){try{sessionStorage.removeItem(uploadStorageKey(userId,projectId,purpose))}catch{/* 不影响已成功的业务事务。 */}}
export function uploadStorageKey(userId:string,projectId:string,purpose:UploadPurpose){return 'buildcare:upload-refs:'+encodeURIComponent(userId)+':'+encodeURIComponent(projectId)+':'+purpose}
