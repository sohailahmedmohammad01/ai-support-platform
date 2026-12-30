import type { ReactNode } from 'react';
import type { ShopId } from './api';

/** The top of the page, with the shop's sign. The sign moves while the assistant is working. */
export function Banner({ shop, kicker, title, tagline, children }: {
  shop: ShopId; kicker: string; title: string; tagline: string; children?: ReactNode;
}) {
  return (
    <header className="banner">
      <div className="wide">
        <div className="names">
          <p className="kicker">{kicker}</p>
          <h1>{title}</h1>
          <p className="tagline">{tagline}</p>
        </div>
        {children}
        {shop === 'lamp-shop' ? <Lamp /> : <Cup />}
      </div>
    </header>
  );
}

function Lamp() {
  return (
    <svg className="sign lamp" viewBox="0 0 220 180" aria-hidden="true">
      <defs>
        <linearGradient id="light" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stopColor="#ffc75a" stopOpacity=".85" />
          <stop offset="1" stopColor="#ffc75a" stopOpacity="0" />
        </linearGradient>
      </defs>
      <path className="glow" d="M76 84 L144 84 L214 180 L6 180 Z" fill="url(#light)" />
      <path className="cord" d="M110 0 V40" />
      <path className="shade" d="M96 40 H124 L146 84 H74 Z" />
      <circle className="bulb" cx="110" cy="87" r="10" />
    </svg>
  );
}

function Cup() {
  return (
    <svg className="sign tea" viewBox="0 0 220 180" aria-hidden="true">
      <path className="steam" d="M96 66 C84 50 108 42 96 24" />
      <path className="steam" d="M116 66 C104 50 128 42 116 24" />
      <path className="steam" d="M136 66 C124 50 148 42 136 24" />
      <path className="cup" d="M66 80 H166 C166 122 148 146 116 146 C84 146 66 122 66 80 Z" />
      <path className="handle" d="M164 92 C194 88 192 126 154 126" />
      <path className="saucer" d="M48 156 H184" />
    </svg>
  );
}
