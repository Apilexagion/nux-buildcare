<script setup lang="ts">
import { computed } from 'vue'
import { changeCity, changeDistrict, changeProvince } from '../lib/regions'
import type { RegionCatalog } from '../lib/regions'
import type { Region } from '../lib/projects'
const props = defineProps<{ modelValue: Region; catalog: RegionCatalog; disabled?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: Region] }>()
const province = computed(() => props.catalog.provinces.find(item => item.code === props.modelValue.provinceCode))
const cities = computed(() => province.value?.children.filter(item => item.level === 'CITY') || [])
const city = computed(() => cities.value.find(item => item.code === props.modelValue.cityCode))
const districts = computed(() => city.value?.children || province.value?.children.filter(item => item.level === 'DISTRICT') || [])
function selectProvince(event: Event) { emit('update:modelValue', changeProvince(props.catalog, (event.target as HTMLSelectElement).value)) }
function selectCity(event: Event) { const code = (event.target as HTMLSelectElement).value; emit('update:modelValue', changeCity(props.modelValue, cities.value.find(item => item.code === code), code === 'manual')) }
function selectDistrict(event: Event) { const code = (event.target as HTMLSelectElement).value; emit('update:modelValue', changeDistrict(props.modelValue, districts.value.find(item => item.code === code), code === 'manual')) }
function manualName(key: 'cityName' | 'districtName', event: Event) { emit('update:modelValue', { ...props.modelValue, [key]: (event.target as HTMLInputElement).value }) }
</script>
<template>
  <fieldset class="project-fieldset" :disabled="disabled"><legend>项目地区</legend>
    <div class="project-form-grid">
      <label>省 / 自治区 / 直辖市<select class="personnel-input" required :value="modelValue.provinceCode" @change="selectProvince"><option value="">请选择省级地区</option><option v-for="node in catalog.provinces" :key="node.code" :value="node.code">{{ node.name }}</option></select></label>
      <label v-if="cities.length || (!districts.length && province)">市级地区<select class="personnel-input" :value="modelValue.manualCity ? 'manual' : modelValue.cityCode || ''" :required="cities.length > 0" @change="selectCity"><option value="">{{ cities.length ? '请选择市级地区' : '无市级层级' }}</option><option v-for="node in cities" :key="node.code" :value="node.code">{{ node.name }}</option><option value="manual">数据未覆盖，手动填写</option></select></label>
      <label v-if="modelValue.manualCity">手填市级名称<input class="personnel-input" :value="modelValue.cityName" required maxlength="80" @input="manualName('cityName', $event)" /></label>
      <label v-if="province && !modelValue.manualCity && (modelValue.cityCode || !cities.length)">区 / 县<select class="personnel-input" :value="modelValue.manualDistrict ? 'manual' : modelValue.districtCode || ''" :required="districts.length > 0" @change="selectDistrict"><option value="">{{ districts.length ? '请选择区县' : '无区县层级' }}</option><option v-for="node in districts" :key="node.code" :value="node.code">{{ node.name }}</option><option value="manual">数据未覆盖，手动填写</option></select></label>
      <label v-if="modelValue.manualDistrict">手填区县名称<input class="personnel-input" :value="modelValue.districtName" required maxlength="80" @input="manualName('districtName', $event)" /></label>
    </div><p class="muted">使用随包离线地区数据；直辖市及特殊层级按实际展示。修改上级地区会清空下级；数据缺失时可手填并保留标记。</p>
  </fieldset>
</template>
