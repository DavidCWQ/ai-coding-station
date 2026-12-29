import MarkdownIt, { type Options } from 'markdown-it'

/** 模型常把分隔线紧贴在段落后。关闭 Setext 标题，避免整段被渲染成大号标题。 */
export function createChatMarkdown(options: Options) {
  return new MarkdownIt(options).disable('lheading')
}
