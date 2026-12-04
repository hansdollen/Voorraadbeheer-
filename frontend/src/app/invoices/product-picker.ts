import { Component, input, output } from '@angular/core';
export const SEARCH_DEBOUNCE_MS = 250;
export type PickerValue = { kind: 'product'; product: { id: string; name: string; stockUnit: string } } | { kind: 'new'; name: string };
@Component({ selector: 'app-product-picker', template: '' })
export class ProductPicker {
  inputId = input.required<string>(); label = input.required<string>(); suggestion = input<string>(''); current = input<{ id: string; name: string } | null>(null);
  picked = output<PickerValue>();
}
