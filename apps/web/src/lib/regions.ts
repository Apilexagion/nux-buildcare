import { ApiError, requestJson } from './api'
import type { Region } from './projects'
export interface RegionNode { code: string; name: string; level: 'PROVINCE' | 'CITY' | 'DISTRICT'; children: RegionNode[] }
export interface RegionCatalog { dataVersion: string; sourceDate: string; coverage: string; provinces: RegionNode[] }
export async function getRegions(): Promise<RegionCatalog> {
  const data = await requestJson('/api/v1/regions') as Record<string, unknown>
  const invalid = (): never => { throw new ApiError('INVALID_RESPONSE', '地区数据格式不正确，请重新获取。') }
  function node(value: unknown, depth = 0): RegionNode {
    if (!value || typeof value !== 'object' || depth > 2) invalid()
    const v = value as Record<string, unknown>
    if (typeof v.code !== 'string' || !/^\d{6}$/.test(v.code) || typeof v.name !== 'string' || !['PROVINCE','CITY','DISTRICT'].includes(String(v.level)) || !Array.isArray(v.children)) invalid()
    return { code: v.code as string, name: v.name as string, level: v.level as RegionNode['level'], children: (v.children as unknown[]).map(child => node(child, depth + 1)) }
  }
  if (!data || typeof data !== 'object' || typeof data.dataVersion !== 'string' || typeof data.sourceDate !== 'string' || typeof data.coverage !== 'string' || !Array.isArray(data.provinces)) invalid()
  return { dataVersion: data.dataVersion as string, sourceDate: data.sourceDate as string, coverage: data.coverage as string, provinces: (data.provinces as unknown[]).map(value => node(value)) }
}
export function emptyRegion(version = ''): Region { return { dataVersion: version, provinceCode: '', provinceName: '', cityName: undefined, districtName: undefined, manualCity: false, manualDistrict: false } }
export function changeProvince(catalog: RegionCatalog, code: string): Region {
  const province = catalog.provinces.find(item => item.code === code)
  return { ...emptyRegion(catalog.dataVersion), provinceCode: province?.code || '', provinceName: province?.name || '' }
}
export function changeCity(value: Region, node?: RegionNode, manual = false): Region {
  return { ...value, cityCode: manual ? undefined : node?.code, cityName: manual ? '' : node?.name, manualCity: manual, districtCode: undefined, districtName: undefined, manualDistrict: manual }
}
export function changeDistrict(value: Region, node?: RegionNode, manual = false): Region { return { ...value, districtCode: manual ? undefined : node?.code, districtName: manual ? '' : node?.name, manualDistrict: manual } }
export function regionLabel(value: Region): string { return [value.provinceName, value.cityName, value.districtName].filter(Boolean).join(' / ') }
