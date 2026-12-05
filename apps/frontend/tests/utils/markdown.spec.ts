import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { mount } from '@vue/test-utils';
import MarkdownContent from '@/components/agreement/MarkdownContent';
import { isSafeHref, parseMarkdown } from '@/utils/markdown';

const render = (source: string) => mount(MarkdownContent, { props: { source } });

describe('Markdown del texto de los términos', () => {
  it('dibuja títulos, párrafos, listas, tablas, separadores y negrita', () => {
    const wrapper = render(
      [
        '# Título',
        '## Sección',
        'Un **dato** y *otro*, con `código`.',
        '',
        '- uno',
        '- dos',
        '  que sigue',
        '',
        '1. primero',
        '',
        '| Dato | Uso |',
        '|---|---|',
        '| Correo | Avisos |',
        '',
        '---',
      ].join('\n'),
    );

    expect(wrapper.find('h1').text()).toBe('Título');
    expect(wrapper.find('h2').text()).toBe('Sección');
    expect(wrapper.find('p strong').text()).toBe('dato');
    expect(wrapper.find('p em').text()).toBe('otro');
    expect(wrapper.find('code').text()).toBe('código');
    expect(wrapper.findAll('ul li').map((li) => li.text())).toEqual(['uno', 'dos que sigue']);
    expect(wrapper.findAll('ol li')).toHaveLength(1);
    expect(wrapper.findAll('th').map((c) => c.text())).toEqual(['Dato', 'Uso']);
    expect(wrapper.findAll('td').map((c) => c.text())).toEqual(['Correo', 'Avisos']);
    expect(wrapper.find('hr').exists()).toBe(true);
  });

  it('une los renglones de un párrafo y corta donde hay «\\» o dos espacios', () => {
    expect(render('uno\ndos').find('p').text()).toBe('uno dos');
    expect(render('uno\ndos').find('br').exists()).toBe(false);
    expect(render('uno\\\ndos  \ntres').findAll('br')).toHaveLength(2);
    expect(render('uno\\\ndos').find('p').text()).not.toContain('\\');
  });

  it('deja a la vista las marcas [POR COMPLETAR]', () => {
    expect(render('Contacto: [POR COMPLETAR: correo].').text()).toBe(
      'Contacto: [POR COMPLETAR: correo].',
    );
  });

  it('no convierte HTML del archivo en elementos', () => {
    const source =
      '<script>alert(1)</script>\n\n<img src=x onerror=alert(1)>\n\n| <b>a</b> |\n|---|\n| <iframe></iframe> |';

    const wrapper = render(source);

    expect(wrapper.find('script').exists()).toBe(false);
    expect(wrapper.find('img').exists()).toBe(false);
    expect(wrapper.find('iframe').exists()).toBe(false);
    expect(wrapper.find('b').exists()).toBe(false);
    expect(wrapper.text()).toContain('<script>alert(1)</script>');
  });

  it.each([
    'javascript:alert(1)',
    'JavaScript:alert',
    'data:text/html;base64,AAAA',
    'vbscript:x',
    '//sitio.invalido',
    '/\\sitio.invalido',
  ])('no enlaza el destino %s', (href) => {
    expect(isSafeHref(href)).toBe(false);
    expect(render(`[ver](${href})`).find('a').exists()).toBe(false);
  });

  it('enlaza destinos seguros en otra pestaña', () => {
    const link = render('[URCDP](https://www.gub.uy/urcdp)').find('a');

    expect(link.attributes('href')).toBe('https://www.gub.uy/urcdp');
    expect(link.attributes('rel')).toBe('noopener noreferrer');
    expect(isSafeHref('mailto:datos@prisma.uy')).toBe(true);
    expect(isSafeHref('/terminos')).toBe(true);
  });

  // El texto publicado, sin fijar su versión: reemplazarlo no debe obligar a tocar esta prueba.
  it('interpreta el archivo publicado sin dejar marcas de formato a la vista', () => {
    // Vitest corre desde apps/frontend.
    const published = readFileSync(
      resolve(process.cwd(), '../backend-core/src/main/resources/agreement/agreement.md'),
      'utf-8',
    );
    const body = published.replace(/\r\n/g, '\n').replace(/^---\n[\s\S]*?\n---\n/, '');

    const wrapper = render(body);

    expect(parseMarkdown(body)[0]).toMatchObject({ type: 'heading', level: 1 });
    expect(wrapper.text()).not.toContain('**');
    expect(wrapper.text()).not.toContain('|---');
    expect(wrapper.text()).not.toMatch(/(^|\s)##\s/);
  });
});
