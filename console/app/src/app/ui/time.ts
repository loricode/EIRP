import { DatePipe } from '@angular/common';
import { Component, input, Pipe, type PipeTransform } from '@angular/core';

@Component({
  selector: 'app-time',
  imports: [DatePipe],
  template: `@if (at(); as moment) {<time [attr.datetime]="moment">{{ moment | date: 'd MMM, HH:mm:ss' }}</time>} @else {—}`,
})
export class Time {
  readonly at = input.required<string | null>();
}

@Pipe({ name: 'duration' })
export class DurationPipe implements PipeTransform {
  transform(seconds: number): string {
    const [h, m, s] = [Math.floor(seconds / 3600), Math.floor((seconds % 3600) / 60), Math.floor(seconds % 60)];
    return h > 0 ? `${h} h ${m} min` : m > 0 ? `${m} min ${s} s` : `${s} s`;
  }
}
