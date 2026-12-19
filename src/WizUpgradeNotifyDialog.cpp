#include "WizUpgradeNotifyDialog.h"
#include "ui_WizUpgradeNotifyDialog.h"

#include <QString>
#include <QWebEngineSettings>
#include <QUrl>
#include <QJsonArray>
#include <QJsonDocument>

#include "utils/WizPathResolve.h"
#include "share/WizWebEngineView.h"
#include "share/WizMisc.h"

WizUpgradeNotifyDialog::WizUpgradeNotifyDialog(const QString& changelogUrl, QWidget *parent)
    : QDialog(parent)
    , ui(new Ui::WizUpgradeNotifyDialog)
{
    m_web = new WizWebEngineView(this);
    ui->setupUi(this);
    ui->webViewLayout->addWidget(m_web);

    if (!changelogUrl.isEmpty())
        m_web->load(QUrl(changelogUrl));

    connect(ui->buttonWait, SIGNAL(clicked()), SLOT(reject()));
    connect(ui->buttonNow, SIGNAL(clicked()), SLOT(accept()));
}

WizUpgradeNotifyDialog::~WizUpgradeNotifyDialog()
{
    delete ui;
}

QString WizUpgradeNotifyDialog::createMarkdownContentPage(const QString &markdownSource)
{
    const QString htmlTemplate = QStringLiteral(R"WIZHTML(<!doctype html>
    <html>
        <head>
            <meta charset="utf-8"/>
            <title>WizNotePlus Release</title>
            <style>
                body {
                    padding: 4px;
                    font-family: -apple-system, "Noto Sans", "Helvetica Neue", Helvetica, "Nimbus Sans L", 
                        Arial, "Liberation Sans", "PingFang SC", "Hiragino Sans GB", "Noto Sans CJK SC", 
                        "Source Han Sans SC", "Source Han Sans CN", "Microsoft YaHei", "Wenquanyi Micro Hei", 
                        "WenQuanYi Zen Hei", "ST Heiti", SimHei, "WenQuanYi Zen Hei Sharp", sans-serif;
                }
            </style>
        </head>
        <body>
            <div style="display: none;" id="content"></div>
            <script src="__WIZ_MARKED_SCRIPT_URL__"></script>
            <script>
                const markdownSource = __WIZ_MARKDOWN_SOURCE_JSON__[0];
                const content = document.getElementById('content');

                function decodeHtmlEntities(value) {
                    if (value === null || value === undefined)
                        return '';

                    return String(value).replace(/&(?:#x([0-9a-f]+);?|#([0-9]+);?|(amp|lt|gt|quot|apos|nbsp|colon|tab|newline);)/gi,
                        function (match, hex, decimal, named) {
                            if (hex) {
                                const code = parseInt(hex, 16);
                                return code >= 0 && code <= 0x10ffff ? String.fromCodePoint(code) : match;
                            }
                            if (decimal) {
                                const code = parseInt(decimal, 10);
                                return code >= 0 && code <= 0x10ffff ? String.fromCodePoint(code) : match;
                            }
                            switch ((named || '').toLowerCase()) {
                            case 'amp': return '&';
                            case 'lt': return '<';
                            case 'gt': return '>';
                            case 'quot': return '"';
                            case 'apos': return "'";
                            case 'nbsp': return ' ';
                            case 'colon': return ':';
                            case 'tab': return '\t';
                            case 'newline': return '\n';
                            default: return match;
                            }
                        });
                }

                function normalizedUrl(url) {
                    return decodeHtmlEntities(url).replace(/[\s\u0000-\u001f\u007f]+/g, '').toLowerCase();
                }

                function isUnsafeCommonMarkdownUrl(url) {
                    if (!url)
                        return false;

                    const normalized = normalizedUrl(url);
                    return normalized.indexOf('javascript:') === 0 || normalized.indexOf('vbscript:') === 0;
                }

                function isUnsafeMarkdownLinkUrl(url) {
                    if (!url)
                        return false;

                    return isUnsafeCommonMarkdownUrl(url) || normalizedUrl(url).indexOf('data:') === 0;
                }

                function isUnsafeMarkdownImageUrl(url) {
                    if (!url)
                        return false;

                    if (isUnsafeCommonMarkdownUrl(url))
                        return true;

                    const normalized = normalizedUrl(url);
                    if (normalized.indexOf('data:') !== 0)
                        return false;

                    return !/^data:image\/(?:png|jpe?g|gif|webp|bmp|avif|x-icon|vnd\.microsoft\.icon|tiff)(?:[;,]|$)/.test(normalized);
                }

                function escapeHtmlAttribute(value) {
                    return decodeHtmlEntities(value)
                        .replace(/&/g, '&amp;')
                        .replace(/"/g, '&quot;')
                        .replace(/'/g, '&#39;')
                        .replace(/</g, '&lt;')
                        .replace(/>/g, '&gt;');
                }

                const renderer = new marked.Renderer();
                renderer.link = function (href, title, text) {
                    if (isUnsafeMarkdownLinkUrl(href))
                        return text;

                    let result = '<a href="' + escapeHtmlAttribute(href) + '"';
                    if (title)
                        result += ' title="' + escapeHtmlAttribute(title) + '"';
                    return result + '>' + text + '</a>';
                };
                renderer.image = function (href, title, text) {
                    if (isUnsafeMarkdownImageUrl(href))
                        return text;

                    let result = '<img src="' + escapeHtmlAttribute(href) + '" alt="' + escapeHtmlAttribute(text) + '"';
                    if (title)
                        result += ' title="' + escapeHtmlAttribute(title) + '"';
                    return result + '>';
                };

                content.innerHTML = marked(markdownSource, { sanitize: true, renderer: renderer });

                const elements = content.querySelectorAll('a, img');
                for (let i = 0; i < elements.length; ++i) {
                    const element = elements[i];
                    const tagName = element.tagName.toLowerCase();
                    if (tagName === 'a' && isUnsafeMarkdownLinkUrl(element.getAttribute('href')))
                        element.removeAttribute('href');
                    else if (tagName === 'img' && isUnsafeMarkdownImageUrl(element.getAttribute('src')))
                        element.removeAttribute('src');
                }

                content.style.display = "block";
            </script>
        </body>
    </html>
    )WIZHTML");

    const QString libFilePath = Utils::WizPathResolve::resourcesPath() + "files/markdown/marked-0.7.0.min.js";
    const QString libFileUrl = QUrl::fromLocalFile(libFilePath).toString();

    QJsonArray markdownSourceArray;
    markdownSourceArray.append(markdownSource);
    QString markdownSourceJson = QString::fromUtf8(
                QJsonDocument(markdownSourceArray).toJson(QJsonDocument::Compact));
    markdownSourceJson.replace(QLatin1String("</"), QLatin1String("<\\/"));
    markdownSourceJson.replace(QLatin1String("<!--"), QLatin1String("\\u003c!--"));
    markdownSourceJson.replace(QChar(0x2028), QLatin1String("\\u2028"));
    markdownSourceJson.replace(QChar(0x2029), QLatin1String("\\u2029"));

    QString html = htmlTemplate;
    html.replace(QLatin1String("__WIZ_MARKED_SCRIPT_URL__"), libFileUrl.toHtmlEscaped());
    html.replace(QLatin1String("__WIZ_MARKDOWN_SOURCE_JSON__"), markdownSourceJson);
    return html;
}

void WizUpgradeNotifyDialog::showMarkdownContent(const QString &markdownSource)
{
    const QString html = createMarkdownContentPage(markdownSource);
    const QString tempHtmlFile = Utils::WizPathResolve::tempPath() + "release_notes.html";
    WizSaveUnicodeTextToUtf8File(tempHtmlFile, html);
    m_web->load(QUrl::fromLocalFile(tempHtmlFile));
}
