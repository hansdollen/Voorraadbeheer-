import { Component, input } from '@angular/core';
@Component({ selector: 'app-product', template: '' })
export class ProductPage { id = input.required<string>(); }
