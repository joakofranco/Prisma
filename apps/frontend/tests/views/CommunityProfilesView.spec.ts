import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const communityProfilesService = vi.hoisted(() => ({
  getAll: vi.fn(),
  getById: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  delete: vi.fn(),
}));
const catalogService = vi.hoisted(() => ({ getVersions: vi.fn(), getControls: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }));

vi.mock('@/services/resources', () => ({ communityProfilesService, catalogService }));
vi.mock('@/composables/useUtils', () => ({ useNotification: () => notification }));

import CommunityProfilesView from '@/views/profiles/CommunityProfilesView.vue';

const profile = (id: string, name: string, locked: boolean, inUse = locked) => ({
  id,
  name,
  description: 'Descripción original',
  catalogVersion: '5.0',
  controlCount: 1,
  locked,
  inUse,
});

const control = {
  id: 'c1',
  code: 'GV.1-1',
  description: 'Control de prueba',
  targetLevel: 1,
  requirementCode: 'GV.1',
  requirementDescription: 'Requisito',
  domain: 'GV',
};

const mounted: Array<{ unmount: () => void }> = [];

async function mountView(profiles = [profile('p1', 'Cerrado', true)]) {
  communityProfilesService.getAll.mockResolvedValue({ data: profiles });
  communityProfilesService.getById.mockImplementation(async (id: string) => ({
    data: { ...profiles.find((p) => p.id === id)!, controlIds: ['c1'] },
  }));
  const wrapper = mount(CommunityProfilesView, { attachTo: document.body });
  mounted.push(wrapper);
  await flushPromises();
  return wrapper;
}

const button = (title: string) =>
  document.body.querySelector<HTMLButtonElement>(`button[title="${title}"]`)!;

const buttonByText = (text: string) =>
  Array.from(document.body.querySelectorAll('button')).find((b) => b.textContent?.trim() === text);

function fieldByLabel<T extends HTMLElement>(label: string): T {
  const el = Array.from(document.body.querySelectorAll<HTMLLabelElement>('label')).find((l) =>
    l.textContent?.trim().startsWith(label),
  );
  return document.getElementById(el!.getAttribute('for')!) as T;
}

// El primer desplegable de versión es el filtro de la lista; el segundo, el del formulario.
const versionSelectsDisabled = () =>
  Array.from(document.body.querySelectorAll<HTMLInputElement>('input'))
    .filter((i) => i.getAttribute('role') === 'combobox')
    .map((i) => i.disabled);

describe('CommunityProfilesView, perfiles en uso', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    catalogService.getVersions.mockResolvedValue({ data: { versions: ['5.0'] } });
    catalogService.getControls.mockResolvedValue({ data: [control] });
    communityProfilesService.update.mockResolvedValue({ data: {} });
  });

  afterEach(() => {
    mounted.splice(0).forEach((w) => w.unmount());
    document.body.innerHTML = '';
  });

  it('lo marca, explica el motivo y no deja eliminarlo', async () => {
    const wrapper = await mountView();

    expect(wrapper.text()).toContain('En uso en evaluaciones aprobadas');
    expect(wrapper.text()).toContain('Partir de un perfil existente');
    expect(button('No se puede eliminar: lo usan evaluaciones aprobadas').disabled).toBe(true);
  });

  it('solo deja editar la descripción y envía lo demás sin cambios', async () => {
    await mountView();

    button('Ver perfil y editar su descripción').click();
    await flushPromises();

    expect(document.body.textContent).toContain('solo se puede editar la descripción');
    expect(fieldByLabel<HTMLInputElement>('Nombre').disabled).toBe(true);
    expect(versionSelectsDisabled()).toEqual([false, true]);
    expect(document.body.querySelector('input[type="file"]')).toBeNull();
    expect(buttonByText('Limpiar todo')).toBeUndefined();
    const domain = document.body.querySelector<HTMLInputElement>(
      'input[aria-label="Seleccionar todos los controles de GV"]',
    )!;
    expect(domain.disabled).toBe(true);

    const description = fieldByLabel<HTMLTextAreaElement>('Descripción');
    expect(description.disabled).toBe(false);
    description.value = 'Reemplazado por otro';
    description.dispatchEvent(new Event('input', { bubbles: true }));
    await flushPromises();
    buttonByText('Guardar Cambios')!.click();
    await flushPromises();

    expect(communityProfilesService.update).toHaveBeenCalledWith('p1', {
      name: 'Cerrado',
      description: 'Reemplazado por otro',
      catalogVersion: '5.0',
      controlIds: ['c1'],
    });
  });

  it('un perfil sin evaluaciones aprobadas se edita y se elimina como antes', async () => {
    const wrapper = await mountView([profile('p2', 'Libre', false)]);

    expect(wrapper.text()).not.toContain('En uso en evaluaciones aprobadas');
    expect(wrapper.text()).not.toContain('Partir de un perfil existente');
    expect(button('Eliminar perfil').disabled).toBe(false);

    button('Editar perfil').click();
    await flushPromises();

    expect(fieldByLabel<HTMLInputElement>('Nombre').disabled).toBe(false);
    expect(document.body.querySelector('input[type="file"]')).not.toBeNull();
    expect(buttonByText('Limpiar todo')).toBeDefined();
  });

  it('con evaluaciones sin aprobar solo bloquea la versión del catálogo y explica por qué', async () => {
    await mountView([profile('p4', 'En curso', false, true)]);

    button('Editar perfil').click();
    await flushPromises();

    expect(versionSelectsDisabled()).toEqual([false, true]);
    expect(document.body.textContent).toContain('La versión del catálogo no se puede cambiar');
    expect(fieldByLabel<HTMLInputElement>('Nombre').disabled).toBe(false);
    expect(buttonByText('Limpiar todo')).toBeDefined();
  });

  it('sin evaluaciones deja cambiar la versión del catálogo', async () => {
    await mountView([profile('p5', 'Sin uso', false)]);

    button('Editar perfil').click();
    await flushPromises();

    expect(versionSelectsDisabled()).toEqual([false, false]);
    expect(document.body.textContent).not.toContain('La versión del catálogo no se puede cambiar');
  });

  it('si quedó bloqueado después de cargar la lista, el detalle manda', async () => {
    await mountView([profile('p3', 'Recién aprobado', false)]);
    communityProfilesService.getById.mockResolvedValue({
      data: { ...profile('p3', 'Recién aprobado', true), controlIds: ['c1'] },
    });

    button('Editar perfil').click();
    await flushPromises();

    expect(fieldByLabel<HTMLInputElement>('Nombre').disabled).toBe(true);
  });
});
