import type { Person, ShopId } from './api';

interface Shop { name: string; about: string; people: Person[]; ideas: string[]; ideasForBen?: string[] }

export const SHOPS: Record<ShopId, Shop> = {
  'lamp-shop': {
    name: 'Lumen Store',
    about: 'Lamps, electronics and clothes',
    people: ['aisha', 'ben', 'lead'],
    ideas: ['Where are my running shoes?', 'How long is the warranty on headphones?',
      'My headphones arrived broken, I want a refund.'],
    ideasForBen: ['Where is my winter jacket?', 'How long is the warranty on a speaker?',
      'My coffee grinder arrived broken, I want a refund.'],
  },
  'tea-shop': {
    name: 'Tea House',
    about: 'Teas, pots and cups',
    people: ['aisha', 'lead'],
    ideas: ['Where is my matcha whisk?', 'How hot should the water be for green tea?',
      'My teapot arrived cracked, I want my money back.'],
  },
};
export const SHOP_IDS = Object.keys(SHOPS) as ShopId[];

export const capital = (name: string) => name.charAt(0).toUpperCase() + name.slice(1);
export const money = (amount: number) => `$${amount.toFixed(2)}`;
export const day = (date: string) =>
  new Date(`${date}T00:00`).toLocaleDateString('en', { month: 'short', day: 'numeric' });
export const minute = (at: string) => at.slice(0, 19).replace('T', ' ');
