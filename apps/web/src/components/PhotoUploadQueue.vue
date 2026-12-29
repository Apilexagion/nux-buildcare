<script setup lang="ts">
import { computed, markRaw, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Button as VanButton, showConfirmDialog, closeDialog } from 'vant'
import { ApiError, asApiError } from '../lib/api'
import type { ProjectSession } from '../lib/projects'
import { requireProjectSession } from '../lib/projects'
import { PHOTO_ACCEPT, PhotoUpload, associable, cancelUpload, getUpload, photoMediaType, uploadStorageKey } from '../lib/fileUploads'
import type { FileView, UploadPurpose, UploadSnapshot } from '../lib/fileUploads'
import { formatBytes } from '../lib/media'
import BusinessPhotoPreview from './BusinessPhotoPreview.vue'
const props=defineProps<{projectId:string;purpose:UploadPurpose;actor:ProjectSession;disabled?:boolean;max?:number}>()
const emit=defineEmits<{'update:files':[files:FileView[]];'update:pending':[pending:boolean];fatal:[error:ApiError]}>()
interface Row {key:number;name:string;bytes:number;file?:File;localUrl?:string;previewFailed?:boolean;snapshot:UploadSnapshot;runner:Pick<PhotoUpload,'run'|'pause'|'snapshot'>}
const preview=ref<InstanceType<typeof BusinessPhotoPreview>|null>(null),confirming=ref(false)
const resumeId=ref('')
const rows=ref<Row[]>([]),busy=ref(false),notice=ref(''),restoring=ref(false),sequence=ref(0)
const maximum=computed(()=>Math.min(props.max||20,20)),ready=computed(()=>rows.value.filter(row=>row.snapshot.phase==='READY'&&row.snapshot.view?.file&&associable(row.snapshot.view.file)).map(row=>row.snapshot.view!.file!))
const storageKey=uploadStorageKey(props.actor.userId,props.projectId,props.purpose)
function imageUrl(row:Row){const file=row.snapshot.view?.file;return row.localUrl||file?.previewUrl||file?.originalUrl||''}
function thumbnailUrl(row:Row){const file=row.snapshot.view?.file;return row.localUrl||file?.thumbnailUrl||file?.previewUrl||file?.originalUrl||''}
const previewRows=computed(()=>rows.value.filter(row=>!!imageUrl(row)))
const photos=computed(()=>previewRows.value.map(row=>({url:imageUrl(row),name:row.name})))
function openPreview(row:Row){const index=previewRows.value.findIndex(value=>value.key===row.key);if(index>=0)void preview.value?.open(index)}
function release(row:Row){row.runner.pause();if(row.localUrl)URL.revokeObjectURL(row.localUrl)}
function localUrl(file?:File){try{return file?URL.createObjectURL(file):undefined}catch{return undefined}}
let alive=true,blocked=false
function persist(){if(!alive||blocked)return;try{const ids=rows.value.map(row=>row.snapshot.view?.id).filter(Boolean);if(ids.length)sessionStorage.setItem(storageKey,JSON.stringify(ids));else sessionStorage.removeItem(storageKey)}catch{notice.value='浏览器禁用会话存储；刷新后请使用上传编号恢复。'}emit('update:files',ready.value)}
function fatal(error:ApiError){if([401,403,409].includes(error.status||0)){blocked=true;preview.value?.close();rows.value.forEach(release);rows.value=[];try{sessionStorage.removeItem(storageKey)}catch{/* 不缓存敏感结果。 */}emit('update:files',[]);emit('fatal',error)}}
function addRow(name:string,bytes:number,file?:File,view?:UploadSnapshot['view']){
  if(!alive||blocked)return
  const key=++sequence.value
  if(view&&rows.value.some(row=>row.snapshot.view?.id===view.id))return
  const runner=markRaw(new PhotoUpload(props.projectId,props.purpose,snapshot=>{if(!alive||blocked)return;const row=rows.value.find(value=>value.key===key);if(!row)return;row.snapshot=snapshot;if(snapshot.error)fatal(snapshot.error);persist()},undefined,view))
  rows.value.push({key,name,bytes,file,localUrl:localUrl(file),runner,snapshot:runner.snapshot});persist()
}
async function actor(){const current=await requireProjectSession();if(!alive||blocked)throw new ApiError('UPLOAD_STOPPED','当前上传页面已关闭，请重新进入。');if(current.userId!==props.actor.userId)throw new ApiError('IDENTITY_CHANGED','登录身份已变化，请重新获取业务页面。',undefined,401);return current}
async function run(row:Row){if(!alive||blocked||busy.value||confirming.value||props.disabled)return;busy.value=true;notice.value='';try{await row.runner.run(row.file,await actor())}catch(failure){const error=asApiError(failure);notice.value=error.message;fatal(error)}finally{if(alive)busy.value=false}}
async function select(event:Event,row?:Row){const input=event.target as HTMLInputElement,files=Array.from(input.files||[]);input.value='';if(!alive||blocked||props.disabled||busy.value)return
  for(const file of files){if(!alive||blocked||confirming.value)break;try{photoMediaType(file);if(row){preview.value?.close();if(row.localUrl)URL.revokeObjectURL(row.localUrl);row.file=file;row.localUrl=localUrl(file);row.previewFailed=false;await run(row);break}if(rows.value.length>=maximum.value){notice.value='本次最多选择'+maximum.value+'张照片。';break}addRow(file.name,file.size,file);await run(rows.value[rows.value.length-1]!)}catch(failure){notice.value=asApiError(failure).message}}
}
async function confirmRow(row:Row,cancel:boolean){
  if(!alive||blocked||busy.value||restoring.value||props.disabled||confirming.value)return false
  confirming.value=true
  try{await showConfirmDialog({title:cancel?'取消临时上传？':'移出这张照片？',message:cancel?'确认取消“'+row.name+'”的临时上传？设备原图保留。':'将“'+row.name+'”移出本次选择，设备原图和已上传文件保留。',confirmButtonText:cancel?'确认取消上传':'确认移出',cancelButtonText:'保留照片',closeOnPopstate:true});return alive&&!blocked&&!busy.value&&!props.disabled&&rows.value.some(value=>value.key===row.key)}catch{return false}finally{confirming.value=false}
}
async function cancel(row:Row){if(!await confirmRow(row,true))return;busy.value=true;try{const view=row.snapshot.view;if(view){await cancelUpload(view.id,await actor());notice.value='临时上传已取消；该操作不代表删除原件或 NAS 文件。'}preview.value?.close();release(row);rows.value=rows.value.filter(value=>value.key!==row.key);persist()}catch(failure){const error=asApiError(failure);notice.value=error.message;fatal(error)}finally{busy.value=false}}
async function remove(row:Row){if(!await confirmRow(row,false))return;preview.value?.close();release(row);rows.value=rows.value.filter(value=>value.key!==row.key);persist()}
async function recover(){if(!alive||blocked||busy.value||restoring.value||confirming.value||props.disabled||rows.value.length>=maximum.value)return;restoring.value=true;try{if(!/^[A-Za-z0-9_-]{1,100}$/.test(resumeId.value.trim()))throw new ApiError('UPLOAD_ID_INVALID','请填写有效的本项目上传编号。');const view=await getUpload(resumeId.value.trim(),await actor());if(!alive||blocked)return;if(view.projectId!==props.projectId||view.purpose!==props.purpose)throw new ApiError('UPLOAD_SCOPE_MISMATCH','上传编号不属于当前项目与照片用途。',undefined,403);if(['CANCELLED','EXPIRED'].includes(view.state))throw new ApiError('UPLOAD_ENDED','该上传已取消或过期。');addRow(view.fileName,view.bytes,undefined,view);resumeId.value=''}catch(failure){const error=asApiError(failure);notice.value=error.message;fatal(error)}finally{restoring.value=false}}
async function restore(){if(!alive||blocked)return;restoring.value=true;try{let ids:unknown=[];try{ids=JSON.parse(sessionStorage.getItem(storageKey)||'[]')}catch{/* 非法本地引用不会发请求。 */}if(!Array.isArray(ids))return;const current=await actor();for(const id of ids.slice(0,maximum.value)){if(!alive||blocked)return;if(typeof id!=='string'||id.length>100)continue;const view=await getUpload(id,current);if(!alive||blocked)return;if(view.projectId!==props.projectId||view.purpose!==props.purpose)throw new ApiError('UPLOAD_SCOPE_MISMATCH','上传记录范围已变化。',undefined,403);if(!['CANCELLED','EXPIRED'].includes(view.state))addRow(view.fileName,view.bytes,undefined,view)}}catch(failure){const error=asApiError(failure);notice.value=error.message;fatal(error)}finally{if(alive)restoring.value=false}}
onMounted(restore);onBeforeUnmount(()=>{alive=false;if(confirming.value)closeDialog();rows.value.forEach(release);emit('update:files',[])})
watch(()=>[rows.value.length,ready.value.length,busy.value,restoring.value],()=>emit('update:pending',busy.value||restoring.value||rows.value.length!==ready.value.length),{immediate:true})
const phaseLabels={IDLE:'待开始',HASHING:'正在校验原图',SENDING:'分片传输中',WAITING:'等待 NAS 持久化确认',READY:'NAS 已就绪，可关联业务',PAUSED:'本地已暂停',ERROR:'尚未就绪'}
</script>
<template>
  <section class="business-upload">
    <h3>照片上传 <span class="muted">{{ ready.length }} / {{ maximum }} 张已就绪</span></h3>
    <p class="muted">单图不超过50 MiB；支持JPEG、PNG、WebP。照片写入公司 NAS 后才能发布。</p>
    <label class="business-file-pick">选择照片<input type="file" :accept="PHOTO_ACCEPT" multiple :disabled="disabled||busy||restoring||confirming||rows.length>=maximum" @change="select($event)" /></label>
    <div class="project-inline-form">
      <label>恢复已有上传编号<input v-model="resumeId" class="personnel-input" maxlength="100" :disabled="disabled||busy||restoring||confirming" autocomplete="off" /></label>
      <van-button size="small" plain :disabled="disabled||busy||restoring||confirming||!resumeId.trim()" @click="recover">恢复上传记录</van-button>
    </div>
    <p v-if="restoring" role="status">正在恢复当前会话的上传编号</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <ul class="business-upload-list"><li v-for="row in rows" :key="row.key">
      <div class="panel-heading"><strong>{{ row.name }}</strong><span class="muted">{{ formatBytes(row.bytes) }}</span></div>
      <button v-if="thumbnailUrl(row)" type="button" class="business-photo-button" :aria-label="'预览'+row.name" @click="openPreview(row)">
        <img v-if="!row.previewFailed" :src="thumbnailUrl(row)" :alt="row.name" @error="row.previewFailed=true" />
        <span v-else>缩略图暂不可用，点击查看大图</span>
      </button>
      <p role="status">{{ phaseLabels[row.snapshot.phase] }}</p>
      <label>上传进度 {{ row.snapshot.percent }}%<progress :value="row.snapshot.percent" max="100" /></label>
      <label>NAS 持久化 <span>{{ row.snapshot.phase==='READY'?'已确认':'未确认' }}</span><progress :value="row.snapshot.phase==='READY'?1:undefined" max="1" /></label>
      <p v-if="row.snapshot.view" class="muted business-wrap">上传编号：{{ row.snapshot.view.id }} · {{ row.snapshot.view.state }}</p>
      <p v-if="row.snapshot.error" class="notice notice--warning">{{ row.snapshot.error.message }}</p>
      <div class="personnel-actions">
        <van-button v-if="busy&&['HASHING','SENDING','WAITING'].includes(row.snapshot.phase)" size="small" plain @click="row.runner.pause()">暂停本地传输 / 等待</van-button>
        <template v-if="!busy&&row.snapshot.phase!=='READY'">
          <label v-if="!row.file&&(!row.snapshot.view||row.snapshot.view.state==='RECEIVING')" class="business-file-pick">重选同一原图续传<input type="file" :accept="PHOTO_ACCEPT" :disabled="disabled||restoring||confirming" @change="select($event,row)" /></label>
          <van-button v-else size="small" plain :disabled="disabled||restoring||confirming" @click="run(row)">重新获取状态并继续</van-button>
          <van-button v-if="row.snapshot.view&&['RECEIVING','TEMP_READY'].includes(row.snapshot.view.state)" size="small" plain :disabled="disabled||restoring||confirming" @click="cancel(row)">取消临时上传</van-button>
        </template>
        <van-button v-if="!busy" size="small" plain :disabled="disabled||restoring||confirming" @click="remove(row)">移出本次选择</van-button>
      </div>
    </li></ul>
    <p class="muted">刷新后仅保留按身份、项目和用途隔离的上传编号；照片不保存在浏览器持久存储中。续传缺片需重新选择同一原图。暂停等待不代表服务端已停止；移出选择不删除历史照片。</p>
    <BusinessPhotoPreview ref="preview" :photos="photos" />
  </section>
</template>
