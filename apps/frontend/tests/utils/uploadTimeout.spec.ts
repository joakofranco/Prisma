import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  UPLOAD_MIN_BYTES_PER_SECOND,
  UPLOAD_SERVER_WAIT_MS,
  formDataBytes,
  isUnconfirmedUpload,
  uploadTimeoutMs,
} from '@/utils/uploadTimeout';

const MB = 1024 * 1024;
// Vitest corre desde apps/frontend.
const repoFile = (path: string) => readFileSync(resolve(process.cwd(), '../..', path), 'utf-8');
const seconds = (path: string, pattern: RegExp) => Number(repoFile(path).match(pattern)?.[1]);

describe('uploadTimeoutMs', () => {
  it('suma a la espera del servidor la transferencia a la velocidad mínima', () => {
    expect(uploadTimeoutMs(0)).toBe(UPLOAD_SERVER_WAIT_MS);
    expect(uploadTimeoutMs(100 * MB)).toBe(988_861);
  });

  it('solo pesa los archivos del formulario', () => {
    const form = new FormData();
    form.append('description', 'un texto largo');
    form.append('file', new Blob(['12345']), 'a.txt');

    expect(formDataBytes(form)).toBe(5);
  });
});

describe('orden de los tiempos de una subida', () => {
  const antivirus = () =>
    seconds('apps/backend-core/src/main/resources/application.yml', /\$\{CLAMAV_TIMEOUT:(\d+)s\}/);

  it.each(['infra/nginx/conf.d/prisma-locations.inc', 'apps/frontend/nginx.conf'])(
    'antivirus < proxy < cliente (%s)',
    (path) => {
      const proxy = seconds(path, /proxy_read_timeout\s+(\d+)s;/);

      expect(antivirus()).toBeLessThan(proxy);
      expect(proxy * 1000).toBeLessThan(UPLOAD_SERVER_WAIT_MS);
    },
  );

  it('el token renovado al empezar alcanza para transferir el archivo más grande', () => {
    const lifespan = seconds('infra/keycloak/realm-prisma.json', /"accessTokenLifespan":\s*(\d+)/);

    expect((100 * MB) / UPLOAD_MIN_BYTES_PER_SECOND).toBeLessThan(lifespan);
  });
});

describe('isUnconfirmedUpload', () => {
  it.each([
    { code: 'ECONNABORTED' },
    { code: 'ETIMEDOUT' },
    { code: 'ERR_NETWORK' },
    { response: { status: 502 } },
    { response: { status: 504 } },
    { response: { status: 524 } },
  ])('no se sabe si se guardó: %j', (err) => {
    expect(isUnconfirmedUpload(err)).toBe(true);
  });

  it.each([
    { code: 'ERR_BAD_REQUEST', response: { status: 400 } },
    { response: { status: 413 } },
    { response: { status: 500 } },
    { code: 'ERR_CANCELED' },
    new Error('otra cosa'),
    undefined,
  ])('el resultado es conocido o es otro error: %j', (err) => {
    expect(isUnconfirmedUpload(err)).toBe(false);
  });
});
