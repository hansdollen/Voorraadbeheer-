// implements: [AC53, T20] — typen uit de gegenereerde client (schema.ts); wijzigt de backend-API, dan faalt de typecheck hier of bij gebruik
import type { components } from './schema';

type S = components['schemas'];
export type SessionInfo = S['SessionInfo'];
export type LoginRequest = S['LoginRequest'];
export type LoginResponse = S['LoginResponse'];
export type MfaSetupResponse = S['MfaSetupResponse'];
export type MfaVerifyRequest = S['MfaVerifyRequest'];
export type TokenPasswordRequest = S['TokenPasswordRequest'];
export type ResetRequest = S['ResetRequest'];
