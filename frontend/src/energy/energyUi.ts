import type {ApiFailure} from '@/lib/api';
import {apiError} from '@/lib/api';

export const pretty = (value: unknown) => String(value || '').replaceAll('_', ' ');
export const money = (value: number | string | null | undefined) => value == null ? '—' : new Intl.NumberFormat('en-IN', {style: 'currency', currency: 'INR', maximumFractionDigits: 0}).format(value as number);
export const number = (value: unknown) => value == null ? '—' : Number(value).toLocaleString('en-IN', {maximumFractionDigits: 2});
export function monthLabel(value?: string | null) {
  if (!/^\d{4}-\d{2}$/.test(value || '')) return 'Period not selected';
  return new Date(`${value}-01T12:00:00`).toLocaleDateString('en-IN', {month: 'short', year: 'numeric'});
}
export function dateLabel(value?: string | null) {
  if (!value) return '';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString('en-IN', {day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit'});
}
export function errorMessage(error: unknown) {
  const detail = (error as ApiFailure | null | undefined)?.response?.data?.detail as {message?: string; errors?: Record<string, string[]>} | undefined;
  if (detail && typeof detail === 'object' && !Array.isArray(detail)) {
    if (detail.message) return detail.message;
    if (detail.errors) return Object.values(detail.errors).flat().join(' ');
  }
  return apiError(detail || (error as ApiFailure | null | undefined)?.message);
}
export function download(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = name;
  anchor.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
export const hasValue = (value: unknown) => value !== undefined && value !== null && value !== '';
export const calculatedLabel = (value: unknown) => !hasValue(value) ? '—' : typeof value === 'number' ? number(value) : String(value);
