<script setup lang="ts">
import { providerLabels, roleLabels } from '../lib/personnel'
import type { UserInput, UserRole } from '../lib/personnel'
const model = defineModel<UserInput>({ required: true })
defineProps<{ roles: UserRole[]; disabled: boolean; roleLocked?: boolean; sourceLocked?: boolean; newUser?: boolean }>()
</script>

<template>
  <div class="personnel-fields">
    <label class="field-label" for="person-name">姓名 <span aria-hidden="true">*</span></label>
    <input id="person-name" v-model="model.displayName" class="personnel-input" required maxlength="50" autocomplete="name" :disabled="disabled" />
    <label class="field-label" for="person-phone">联系电话 <span class="muted">选填</span></label>
    <input id="person-phone" v-model="model.phone" class="personnel-input" type="tel" maxlength="32" autocomplete="tel" :disabled="disabled" />
    <label class="field-label" for="person-role">角色 <span aria-hidden="true">*</span></label>
    <select id="person-role" v-model="model.role" class="personnel-input" required :disabled="disabled || roleLocked">
      <option v-for="role in roles" :key="role" :value="role">{{ roleLabels[role] }}</option>
    </select>
    <p v-if="roleLocked" class="muted">当前账号或在任项目经理的角色受保护；经理变更角色前须先交接。</p>
    <p v-else-if="newUser" class="muted">先建立业务人员档案并完成身份绑定，管理员权限另行确认授予。</p>
    <label class="field-label" for="person-source">身份来源 <span v-if="newUser" aria-hidden="true">*</span></label>
    <select id="person-source" v-model="model.preferredProvider" class="personnel-input" :required="newUser" :disabled="disabled || sourceLocked">
      <option :value="undefined">{{ sourceLocked ? '未指定' : '请选择身份来源' }}</option>
      <option v-for="(label, provider) in providerLabels" :key="provider" :value="provider">{{ label }}</option>
    </select>
    <p v-if="sourceLocked" class="muted">已绑定人员的身份来源不可直接修改，已有真实绑定均会保留。</p>
  </div>
</template>
