import MarkdownIt from "markdown-it";

export interface RenderOptions {
  /** Single newline -> <br>. False = strict CommonMark/GFM, True = WYSIWYG-style line breaks. */
  breaks: boolean;
}

export function createMarkdownRenderer(options: RenderOptions): MarkdownIt {
  return new MarkdownIt({
    html: false,
    linkify: true,
    typographer: false,
    breaks: options.breaks,
  });
}

export function renderMarkdown(src: string, options: RenderOptions): string {
  const md = createMarkdownRenderer(options);
  return md.render(src);
}
