import { afterEach,describe,expect,it,vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { ApiError } from '../src/lib/api'
import type { ProjectSession } from '../src/lib/projects'
import { PHOTO_LIMIT,PhotoUpload,associable,clearUploadReferences,getUpload,internalFileUrl,parseFile,parseUpload,photoMediaType,sha256,uploadStorageKey,uploadTransport } from '../src/lib/fileUploads'
import type { FileView,UploadTransport,UploadView } from '../src/lib/fileUploads'
const actor:ProjectSession={authenticated:true,bound:true,provider:'wecom',role:'SUPER_ADMIN',userId:'fixture-user',csrfToken:'fixture-csrf'}
const file=new File([new Uint8Array([1,2,3,4,5,6,7,8])],'fixture.jpg',{type:'image/jpeg'})
const baseFile:FileView={id:'file-id',fileName:'fixture.jpg',mediaType:'image/jpeg',bytes:8,sha256:'a'.repeat(64),state:'WEDRIVE_READY',originalUrl:'/api/v1/files/file-id/content?variant=original',thumbnailUrl:'/api/v1/files/file-id/content?variant=thumbnail',previewUrl:'/api/v1/files/file-id/content?variant=preview'}
const base:UploadView={id:'upload-id',projectId:'project-id',fileId:'file-id',purpose:'RECTIFICATION_BEFORE',fileName:'fixture.jpg',mediaType:'image/jpeg',bytes:8,sha256:'a'.repeat(64),state:'RECEIVING',partBytes:2,partCount:4,uploadedParts:[],expiresAt:'2026-12-08T00:00:00Z'}
const response=(value:unknown,status=200)=>new Response(JSON.stringify(value),{status,headers:{'Content-Type':'application/json'}})
afterEach(()=>vi.unstubAllGlobals())
describe('业务照片边界与内部URL',()=>{
  it('单图恰好50MiB允许，空文件与多一字节拒绝',()=>{expect(PHOTO_LIMIT).toBe(52428800);expect(photoMediaType({size:PHOTO_LIMIT,type:'image/png',name:'a.png'})).toBe('image/png');for(const size of [0,PHOTO_LIMIT+1])expect(()=>photoMediaType({size,type:'image/png',name:'a.png'})).toThrow()})
  it.each(['image/heic','image/avif','image/gif','image/svg+xml','application/octet-stream'])('本阶段未支持格式不能靠后缀通过 %s',type=>{expect(()=>photoMediaType({size:8,type,name:'a.jpg'})).toThrow()})
  it('浏览器缺MIME可用受支持后缀，但最终仍需服务端解码',()=>{expect(photoMediaType({size:8,type:'',name:'a.JPEG'})).toBe('image/jpeg');expect(()=>photoMediaType({size:8,type:'',name:'a.heic'})).toThrow()})
  it.each(['https://upstream.invalid/image','//upstream.invalid/x','data:image/png;base64,QQ==','javascript:alert(1)','/api/v1/\\evil','/api/v1/x#fragment','/files/outside','/api/v1/files/../admin/preview','/api/v1/files/%2e%2e/preview','/api/v1/files/a/original?upstream=evil'])('拒绝上游、脚本或范围外照片地址 %s',url=>{expect(()=>internalFileUrl(url)).toThrow()})
  it('允许本站鉴权URL，剥除文件响应附加字段，不把暂存当可关联',()=>{expect(parseFile({...baseFile,cookie:'not-returned'})).not.toHaveProperty('cookie');expect(associable({...baseFile,state:'TEMP_READY'})).toBe(false);expect(associable(baseFile)).toBe(true);expect(associable({...baseFile,state:'NAS_VERIFIED'})).toBe(true)})
  it('拒绝矛盾READY、重复分片与任意用途',()=>{const base={id:'upload-id',projectId:'project-id',fileId:'file-id',purpose:'RECTIFICATION_BEFORE',fileName:'fixture.jpg',mediaType:'image/jpeg',bytes:8,sha256:'a'.repeat(64),state:'RECEIVING',partBytes:2097152,partCount:1,uploadedParts:[],expiresAt:'2026-12-08T00:00:00Z'};expect(parseUpload({...base,remotePath:'not-returned'})).not.toHaveProperty('remotePath');for(const value of [{...base,state:'WEDRIVE_READY'},{...base,uploadedParts:[1,1]},{...base,partCount:99},{...base,purpose:'ARBITRARY'},{...base,file:{...baseFile,sha256:'b'.repeat(64)}}])expect(()=>parseUpload(value)).toThrow()})
  it('上传引用按身份、项目和用途隔离且仅存ID',()=>{expect(uploadStorageKey('a','p','HIDDEN')).not.toBe(uploadStorageKey('b','p','HIDDEN'));expect(uploadStorageKey('a','p','HIDDEN')).not.toBe(uploadStorageKey('a','p','RECTIFICATION_AFTER'));const storage={removeItem:vi.fn()};vi.stubGlobal('sessionStorage',storage);clearUploadReferences('a','p','HIDDEN');expect(storage.removeItem).toHaveBeenCalledWith(uploadStorageKey('a','p','HIDDEN'));const queue=readFileSync(new URL('../src/components/PhotoUploadQueue.vue',import.meta.url),'utf8');expect(queue).toContain('JSON.stringify(ids)');expect(queue).not.toMatch(/JSON\.stringify\((?:rows|file|actor|session)/)})
})
describe('可恢复分片与两段状态',()=>{
  it('最多3片并发，确认收片后再complete，只有微盘READY产生可关联文件',async()=>{
    const hash=await sha256(file),view={...base,sha256:hash},ready={...view,state:'WEDRIVE_READY',uploadedParts:[1,2,3,4],file:{...baseFile,sha256:hash}},temp={...view,state:'TEMP_READY',uploadedParts:[1,2,3,4]};let active=0,max=0;const stages:string[]=[],parts:number[]=[]
    const transport:UploadTransport={get:vi.fn().mockResolvedValueOnce(temp).mockResolvedValueOnce(ready),create:vi.fn().mockResolvedValue(view),part:vi.fn(async(_v,index)=>{active++;max=Math.max(max,active);parts.push(index);await new Promise(r=>setTimeout(r,2));active--;return view}),action:vi.fn().mockResolvedValue({...view,state:'UPLOADING'})}
    const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',value=>stages.push(value.phase),transport,undefined,1);await upload.run(file,actor)
    expect(max).toBe(3);expect(parts.sort()).toEqual([1,2,3,4]);expect(stages).toContain('SENDING');expect(stages).toContain('WAITING');expect(upload.snapshot.phase).toBe('READY');expect(upload.snapshot.percent).toBe(100);expect(transport.action).toHaveBeenCalledWith(view.id,'complete',actor,expect.any(AbortSignal))
  })
  it('分片收齐后GET仍RECEIVING时主动complete并轮询至NAS就绪',async()=>{
    const hash=await sha256(file),receiving={...base,sha256:hash,uploadedParts:[1,2,3,4]},temp={...receiving,state:'TEMP_READY'},ready={...receiving,state:'WEDRIVE_READY',file:{...baseFile,sha256:hash}}
    const transport:UploadTransport={get:vi.fn().mockResolvedValueOnce(receiving).mockResolvedValueOnce(temp).mockResolvedValueOnce(ready),create:vi.fn().mockResolvedValue(receiving),part:vi.fn().mockResolvedValue(receiving),action:vi.fn().mockResolvedValue(temp)}
    const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,undefined,1);await upload.run(file,actor)
    expect(upload.snapshot.phase).toBe('READY');expect(transport.action).toHaveBeenCalledWith(receiving.id,'complete',actor,expect.any(AbortSignal))
  })
  it('恢复的RECEIVING上传分片已齐全时无需原图即可主动complete',async()=>{
    const hash=await sha256(file),receiving={...base,sha256:hash,uploadedParts:[1,2,3,4]},temp={...receiving,state:'TEMP_READY'},ready={...receiving,state:'WEDRIVE_READY',file:{...baseFile,sha256:hash}}
    const transport:UploadTransport={get:vi.fn().mockResolvedValueOnce(receiving).mockResolvedValueOnce(temp).mockResolvedValueOnce(ready),create:vi.fn(),part:vi.fn(),action:vi.fn().mockResolvedValue(temp)}
    const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,receiving,1);await upload.run(undefined,actor)
    expect(upload.snapshot.phase).toBe('READY');expect(transport.part).not.toHaveBeenCalled();expect(transport.action).toHaveBeenCalledWith(receiving.id,'complete',actor,expect.any(AbortSignal))
  })
  it('恢复前GET核对且仅补缺片，不重新创建会话',async()=>{
    const hash=await sha256(file),view={...base,sha256:hash,uploadedParts:[1,3]},ready={...view,state:'WEDRIVE_READY',uploadedParts:[1,2,3,4],file:{...baseFile,sha256:hash}}
    const transport:UploadTransport={get:vi.fn().mockResolvedValueOnce(view).mockResolvedValueOnce({...view,state:'TEMP_READY'}),create:vi.fn(),part:vi.fn().mockResolvedValue(view),action:vi.fn().mockResolvedValue(ready)}
    const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,view);await upload.run(file,actor);expect(transport.create).not.toHaveBeenCalled();expect(vi.mocked(transport.part).mock.calls.map(call=>call[1]).sort()).toEqual([2,4]);expect(upload.snapshot.phase).toBe('READY')
  })
  it('重选错误原图或错误项目用途不能传分片',async()=>{
    const transport:UploadTransport={get:vi.fn().mockResolvedValue(base),create:vi.fn(),part:vi.fn(),action:vi.fn()};const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,base);await upload.run(file,actor);expect(upload.snapshot.error?.code).toBe('ORIGINAL_MISMATCH');expect(transport.part).not.toHaveBeenCalled();const mismatch=new PhotoUpload('other-project','RECTIFICATION_BEFORE',()=>{},transport,base);await mismatch.run(file,actor);expect(mismatch.snapshot.error?.status).toBe(403);expect(transport.action).not.toHaveBeenCalled()
  })
  it('微盘未配置保留TEMP_READY并明确失败，显式重试先GET后retry',async()=>{
    const temp={...base,state:'TEMP_READY',uploadedParts:[1,2,3,4]},retry={...temp,lastError:'WEDRIVE_NOT_CONFIGURED'},ready={...temp,state:'WEDRIVE_READY',file:baseFile}
    const transport:UploadTransport={get:vi.fn().mockResolvedValueOnce(temp).mockResolvedValueOnce(retry),create:vi.fn(),part:vi.fn(),action:vi.fn().mockRejectedValueOnce(new ApiError('WEDRIVE_NOT_CONFIGURED','尚未配置微盘',undefined,503)).mockResolvedValueOnce(ready)}
    const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,temp);await upload.run(undefined,actor);expect(upload.snapshot.phase).toBe('ERROR');expect(upload.snapshot.view?.state).toBe('TEMP_READY');expect(upload.snapshot.view?.file).toBeUndefined();await upload.run(undefined,actor);expect(vi.mocked(transport.action).mock.calls.map(call=>call[1])).toEqual(['complete','retry']);expect(upload.snapshot.phase).toBe('READY')
  })
  it('远端写入结果未知不盲目retry或complete',async()=>{const view={...base,state:'RECOVERY_REQUIRED'},transport:UploadTransport={get:vi.fn().mockResolvedValue(view),create:vi.fn(),part:vi.fn(),action:vi.fn()};const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,view);await upload.run(undefined,actor);expect(upload.snapshot.error?.code).toBe('UPLOAD_RECOVERY_REQUIRED');expect(transport.action).not.toHaveBeenCalled();expect(transport.part).not.toHaveBeenCalled()})
  it('暂停后迟到READY不能恢复成功状态',async()=>{let finish:(value:UploadView)=>void=()=>{};const waiting=new Promise<UploadView>(resolve=>{finish=resolve}),transport:UploadTransport={get:vi.fn().mockReturnValue(waiting),create:vi.fn(),part:vi.fn(),action:vi.fn()};const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},transport,base),running=upload.run(undefined,actor);upload.pause();finish({...base,state:'WEDRIVE_READY',file:baseFile});await running;expect(upload.snapshot.phase).toBe('PAUSED');expect(upload.snapshot.view?.file).toBeUndefined()})
})
describe('已部署文件内容接口契约',()=>{
  it('允许没有衍生图的TEMP_READY与READY，原图仍经本站鉴权',()=>{
    const original={...baseFile,thumbnailUrl:null,previewUrl:null}
    expect(parseFile(original)).toEqual(original)
    const {thumbnailUrl: _thumbnail, previewUrl: _preview, ...omitted} = original
    expect(parseFile(omitted)).toEqual(original)
    expect(parseFile({...omitted,thumbnailUrl:undefined,previewUrl:undefined})).toEqual(original)
    for(const state of ['TEMP_READY','WEDRIVE_READY']){
      const view={...base,state,partBytes:2097152,partCount:1,uploadedParts:[1],file:{...original,state}}
      expect(parseUpload(view).file?.thumbnailUrl).toBeNull()
    }
  })
  it.each([
    {originalUrl:'/api/v1/files/other/content?variant=original'},
    {originalUrl:'/api/v1/files/file-id/content?variant=preview'},
    {thumbnailUrl:'/api/v1/files/file-id/content?variant=original'},
    {previewUrl:'/api/v1/files/file-id/content?variant=preview&redirect=evil'},
    {previewUrl:'/api/v1/files/file-id/content?variant=preview#fragment'},
    {previewUrl:'/api/v1/files/file-id/preview'},
    {originalUrl:null},
    {thumbnailUrl:''},
    {id:'../other'},
  ])('拒绝串文件、串变体和额外参数 %#',change=>{
    expect(()=>parseFile({...baseFile,...change})).toThrow()
  })
  it('真实HTTP结构从TEMP_READY到微盘READY完整解析，不把暂存当成功',async()=>{
    const {thumbnailUrl: _thumbnail, previewUrl: _preview, ...originalPayload} = baseFile
    const tempPayload={...base,state:'TEMP_READY',partBytes:2097152,partCount:1,uploadedParts:[1],file:{...originalPayload,state:'TEMP_READY'}}
    const uploadingPayload={...tempPayload,state:'UPLOADING'}
    const readyPayload={...tempPayload,state:'WEDRIVE_READY',file:originalPayload}
    const temp=parseUpload(tempPayload)
    const fetch=vi.fn().mockResolvedValueOnce(response(tempPayload)).mockResolvedValueOnce(response(uploadingPayload)).mockResolvedValueOnce(response(readyPayload))
    vi.stubGlobal('fetch',fetch)
    const upload=new PhotoUpload('project-id','RECTIFICATION_BEFORE',()=>{},undefined,temp,1)
    await upload.run(undefined,actor)
    expect(upload.snapshot.phase).toBe('READY')
    expect(upload.snapshot.view?.file?.originalUrl).toBe('/api/v1/files/file-id/content?variant=original')
    expect(fetch.mock.calls.map(call=>call[0])).toEqual(['/api/v1/file-uploads/upload-id','/api/v1/file-uploads/upload-id/complete','/api/v1/file-uploads/upload-id'])
  })
})
describe('真实上传HTTP边界',()=>{
  it('分片为二进制、带每片hash与CSRF，不暴露upstream URL',async()=>{const view={...base,partBytes:2097152,partCount:1};const fetch=vi.fn().mockResolvedValue(response(view));vi.stubGlobal('fetch',fetch);await uploadTransport.part(view,1,file,'b'.repeat(64),actor,new AbortController().signal);const [url,options]=fetch.mock.calls[0]!;expect(url).toBe('/api/v1/file-uploads/upload-id/parts/1');expect(options.headers['Content-Type']).toBe('application/octet-stream');expect(options.headers['X-Part-SHA256']).toBe('b'.repeat(64));expect(options.headers['X-CSRF-Token']).toBe(actor.csrfToken);expect(options.credentials).toBe('same-origin');expect(options.cache).toBe('no-store');expect(options.body).toBe(file)})
  it.each([401,403,409])('上传鉴权/冲突保持明确HTTP状态 %d',async status=>{vi.stubGlobal('fetch',vi.fn().mockResolvedValue(response({code:'CHANGED',message:'状态变化'},status)));await expect(getUpload(base.id,actor)).rejects.toMatchObject({code:'CHANGED',status})})
})
