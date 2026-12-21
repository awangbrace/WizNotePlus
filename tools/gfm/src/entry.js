import {micromark} from 'micromark'
import {gfmTable, gfmTableHtml} from 'micromark-extension-gfm-table'
import {gfmTaskListItem, gfmTaskListItemHtml} from 'micromark-extension-gfm-task-list-item'
import {gfmStrikethrough, gfmStrikethroughHtml} from 'micromark-extension-gfm-strikethrough'
import {gfmAutolinkLiteral, gfmAutolinkLiteralHtml} from 'micromark-extension-gfm-autolink-literal'
import {gfmTagfilterHtml} from 'micromark-extension-gfm-tagfilter'

globalThis.WizMicromarkGfm = {
  micromark,
  gfmTable,
  gfmTableHtml,
  gfmTaskListItem,
  gfmTaskListItemHtml,
  gfmStrikethrough,
  gfmStrikethroughHtml,
  gfmAutolinkLiteral,
  gfmAutolinkLiteralHtml,
  gfmTagfilterHtml
}
