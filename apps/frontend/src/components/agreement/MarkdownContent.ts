import { computed, defineComponent, h, type VNodeChild } from 'vue';
import { parseMarkdown, type Block, type Inline } from '@/utils/markdown';

const HEADING_CLASS: Record<number, string> = {
  1: 'text-2xl font-bold text-slate-900 dark:text-white',
  2: 'text-lg font-semibold text-slate-900 dark:text-white pt-2',
};
const SUBHEADING_CLASS = 'text-base font-semibold text-slate-900 dark:text-white';

// Todo el texto llega a h() como cadena: Vue lo escapa. No se usa innerHTML en ningún punto.
function inline(nodes: Inline[]): VNodeChild[] {
  return nodes.map((node) => {
    switch (node.type) {
      case 'text':
        return node.text;
      case 'code':
        return h('code', { class: 'font-mono text-[0.9em]' }, node.text);
      case 'break':
        return h('br');
      case 'strong':
        return h('strong', { class: 'font-semibold' }, inline(node.children));
      case 'em':
        return h('em', inline(node.children));
      case 'link':
        return h(
          'a',
          {
            href: node.href,
            target: '_blank',
            rel: 'noopener noreferrer',
            class: 'text-blue-700 underline dark:text-blue-300',
          },
          inline(node.children),
        );
    }
  });
}

function cell(tag: 'th' | 'td', content: Inline[]) {
  return h(
    tag,
    {
      class: [
        'border border-slate-300 dark:border-slate-600 px-3 py-2 text-left align-top',
        tag === 'th' && 'bg-slate-100 dark:bg-slate-700 font-semibold',
      ],
    },
    inline(content),
  );
}

function block(node: Block): VNodeChild {
  switch (node.type) {
    case 'heading':
      return h(
        `h${node.level}`,
        { class: HEADING_CLASS[node.level] ?? SUBHEADING_CLASS },
        inline(node.content),
      );
    case 'paragraph':
      return h('p', inline(node.content));
    case 'rule':
      return h('hr', { class: 'border-slate-200 dark:border-slate-700' });
    case 'list':
      return h(
        node.ordered ? 'ol' : 'ul',
        { class: ['pl-6 space-y-1', node.ordered ? 'list-decimal' : 'list-disc'] },
        node.items.map((item) => h('li', inline(item))),
      );
    case 'table':
      // Con desplazamiento propio en pantallas angostas; enfocable para recorrerla con teclado.
      return h('div', { class: 'overflow-x-auto', tabindex: 0 }, [
        h('table', { class: 'w-full border-collapse' }, [
          h('thead', [
            h(
              'tr',
              node.header.map((c) => cell('th', c)),
            ),
          ]),
          h(
            'tbody',
            node.rows.map((row) =>
              h(
                'tr',
                row.map((c) => cell('td', c)),
              ),
            ),
          ),
        ]),
      ]);
  }
}

export default defineComponent({
  name: 'MarkdownContent',
  props: { source: { type: String, required: true } },
  setup(props) {
    const blocks = computed(() => parseMarkdown(props.source));
    return () =>
      h(
        'div',
        { class: 'space-y-3 text-sm leading-relaxed text-slate-700 dark:text-slate-300' },
        blocks.value.map(block),
      );
  },
});
