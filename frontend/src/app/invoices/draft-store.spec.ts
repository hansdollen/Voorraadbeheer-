// implements: [ux.error_ux.anon, S3, T22] — conceptwijzigingen blijven lokaal bewaard bij verlopen sessie
import { clearDraft, loadDraft, saveDraft } from './draft-store';

describe('draft-store', () => {
  beforeEach(() => sessionStorage.clear());

  it('opslaan en terughalen voor dezelfde factuur en versie', () => {
    saveDraft('i1', 3, [{ lineNo: 1, quantity: '6' }]);
    expect(loadDraft('i1', 3)).toEqual([{ lineNo: 1, quantity: '6' }]);
  });

  it('andere versie (iemand anders wijzigde) -> geen concept, oud concept weg', () => {
    saveDraft('i1', 3, [{ lineNo: 1 }]);
    expect(loadDraft('i1', 4)).toBeNull();
    expect(loadDraft('i1', 3)).toBeNull();
  });

  it('wissen na opslaan op de server', () => {
    saveDraft('i1', 3, [{ lineNo: 1 }]);
    clearDraft('i1');
    expect(loadDraft('i1', 3)).toBeNull();
  });

  it('opslag niet beschikbaar of kapot -> geen crash', () => {
    const spy = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('quota'); });
    expect(() => saveDraft('i1', 3, [])).not.toThrow();
    spy.mockRestore();
    sessionStorage.setItem('voorraad.concept.i1', '{kapot');
    expect(loadDraft('i1', 3)).toBeNull();
  });
});
