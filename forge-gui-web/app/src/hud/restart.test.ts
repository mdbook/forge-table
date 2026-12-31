import { describe, expect, it } from 'vitest';
import { restartText } from './TableHud';

describe('restart banner', () => {
  it('counts down to the restart and says the game is saved', () => {
    const saved = 'Your game is saved and picks up after the update (a game with a guest ends).';
    expect(restartText(null, 0)).toBeNull();
    expect(restartText(60_000, 0)).toBe(`Server restarting in 60 s. ${saved}`);
    expect(restartText(60_000, 59_100)).toBe(`Server restarting in 1 s. ${saved}`);
    expect(restartText(60_000, 61_000)).toBe(`Server restarting now. ${saved}`);
  });
});
