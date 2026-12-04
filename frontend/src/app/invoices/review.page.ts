import { Component, input } from '@angular/core';
@Component({ selector: 'app-review', template: '' })
export class ReviewPage { id = input.required<string>(); }
