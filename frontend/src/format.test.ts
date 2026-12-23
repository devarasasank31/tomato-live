import { describe, expect, it } from 'vitest';
import { formatDistance, formatEta, formatMoney, formatTime, shortId } from './format';

describe('formatMoney', () => {
  it('converts integer cents to a currency string', () => {
    expect(formatMoney(23000)).toBe('$230.00');
    expect(formatMoney(5)).toBe('$0.05');
  });
});

describe('formatEta', () => {
  it('renders null as an em dash', () => {
    expect(formatEta(null)).toBe('—');
  });
  it('renders sub-minute ETAs as <1 min', () => {
    expect(formatEta(45)).toBe('<1 min');
  });
  it('rounds minutes', () => {
    expect(formatEta(147)).toBe('2 min');
    expect(formatEta(60)).toBe('1 min');
  });
});

describe('formatDistance', () => {
  it('uses metres below a kilometre and one decimal above', () => {
    expect(formatDistance(320)).toBe('320 m');
    expect(formatDistance(2140)).toBe('2.1 km');
    expect(formatDistance(null)).toBe('—');
  });
});

describe('formatTime', () => {
  it('formats an ISO timestamp as 24h wall clock', () => {
    expect(formatTime('2026-01-05T14:03:25Z')).toMatch(/^\d{2}:\d{2}:\d{2}$/);
  });
  it('returns an em dash for null or invalid input', () => {
    expect(formatTime(null)).toBe('—');
    expect(formatTime('not-a-date')).toBe('—');
  });
});

describe('shortId', () => {
  it('truncates to eight characters for dense tables', () => {
    expect(shortId('3044d4a1-aaaa-bbbb-cccc-000000000000')).toBe('3044d4a1');
  });
});
