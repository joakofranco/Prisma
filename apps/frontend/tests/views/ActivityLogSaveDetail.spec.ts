import { describe, it, expect, vi, afterEach } from 'vitest';
import { mount, flushPromises, enableAutoUnmount } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const auditLogsService = vi.hoisted(() => ({ getAll: vi.fn(), exportCsv: vi.fn() }));
vi.mock('@/services/resources', () => ({ auditLogsService }));

import ActivityLogView from '@/views/activity/ActivityLogView.vue';
import { saveProgressDetail } from '@/utils/saveProgressDetail';

enableAutoUnmount(afterEach);

const payload = JSON.stringify({
  origin: 'MANUAL',
  controls: [
    { code: 'GV.1-1', from: null, to: true, observationsChanged: false },
    { code: 'GV.1-2', from: true, to: true, observationsChanged: true, changedBy: ['otro'] },
    { code: 'GV.1-3', from: false, to: null, observationsChanged: false, automatic: true },
  ],
  subcategoryComments: [{ name: 'Misión', change: 'REMOVED' }],
});

describe('Bitácora: detalle del guardado', () => {
  it('describe cada cambio', () => {
    expect(saveProgressDetail(payload)).toEqual({
      origin: 'Guardado manual',
      lines: [
        'Control GV.1-1: sin respuesta → Cumple',
        'Control GV.1-2: observación modificada (incluye cambios de otro usuario)',
        'Control GV.1-3: No cumple → sin respuesta (automático)',
        'Comentario de «Misión»: eliminado',
      ],
    });
    expect(saveProgressDetail('no es json')).toBeNull();
    expect(saveProgressDetail(null)).toBeNull();
  });

  it('se abre desde la entrada «Progreso Guardado»', async () => {
    setActivePinia(createPinia());
    auditLogsService.getAll.mockResolvedValue({
      data: {
        data: [
          {
            id: '1',
            action: 'SAVE_PROGRESS',
            resource: 'evaluation:abc',
            payload,
            createdAt: '2026-12-04T10:00:00Z',
          },
        ],
        total: 1,
      },
    });
    const wrapper = mount(ActivityLogView);
    await flushPromises();
    expect(wrapper.text()).toContain('Progreso Guardado');

    await wrapper.find('[data-testid="show-detail"]').trigger('click');
    await flushPromises();

    expect(document.body.textContent).toContain('Control GV.1-1: sin respuesta → Cumple');
  });
});
