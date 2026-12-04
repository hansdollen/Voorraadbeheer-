export interface StatusInfo { status: string; label: string; icon: string; tone: string; filter?: string }
export const STATUS: StatusInfo[] = [];
export function statusInfo(_s: string): StatusInfo { return { status: '', label: '', icon: '', tone: '' }; }
