#include "WizDocumentWebView.h"

#include <QRunnable>
#include <QList>
#include <QMimeData>
#include <QUrl>
#include <QUrlQuery>
#include <QRegularExpression>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QImage>
#include <QJsonArray>
#include <QJsonDocument>
#include <QString>
#include <QRegExp>
#include <QAction>
#include <QMenu>
#include <QContextMenuEvent>
#include <QPrinter>
#include <QFileDialog>
#include <QTextEdit>
#include <QMultiMap>
#include <QPrintDialog>
#include <QPrinterInfo>
#include <QMessageBox>
#include <QPushButton>
#include <QProcess>
#include <QFileSystemWatcher>
#include <QCommandLineParser>
#include <QTimer>
#include <QEventLoop>
#include <QTextDocument>
#include <QPointer>
#include <QDateTime>
#include <QCryptographicHash>
#include <cctype>

#include <QApplication>
#include <QUndoStack>
#include <QDesktopServices>
#include <QNetworkDiskCache>
#include <QWebEngineProfile>

#ifdef Q_OS_MAC
#include <QMacPasteboardMime>
#endif

#include "share/WizGlobal.h"
#include "share/WizMisc.h"
#include "share/WizAnalyzer.h"
#include "share/WizMessageBox.h"
#include "share/WizObjectDataDownloader.h"
#include "share/WizThreads.h"

#include "WizDef.h"

#include "utils/WizPathResolve.h"
#include "utils/WizLogger.h"
#include "utils/WizMisc.h"
#include "utils/WizStyleHelper.h"

#include "database/WizDatabaseManager.h"

#include "sync/WizAvatarHost.h"
#include "sync/WizToken.h"
#include "sync/WizApiEntry.h"
#include "sync/WizKMServer.h"
#include "core/WizAccountManager.h"
#include "core/WizNoteManager.h"

#include "widgets/WizCodeEditorDialog.h"
#include "widgets/WizScreenShotWidget.h"
#include "widgets/WizEmailShareDialog.h"
#include "widgets/WizShareLinkDialog.h"
#include "widgets/WizScrollBar.h"
#include "widgets/WizExecutingActionDialog.h"

#include "mac/WizMacHelper.h"

#include "WizMainWindow.h"
#include "WizDocumentTransitionView.h"
#include "WizFileImporter.h"
#include "WizFileExporter.h"

#include "html/WizHtmlReader.h"
#include "api/ApiWizHtmlEditorApp.h"
#include "jsplugin/JSPluginManager.h"

#include "WizTitleBar.h"
#include "WizDocumentView.h"
#include "WizSearchReplaceWidget.h"
#include "WizEditorInsertLinkForm.h"
#include "WizEditorInsertTableForm.h"
#include "WizSvgEditorDialog.h"

enum WizLinkType {
    WizLink_Doucment,
    WizLink_Attachment
};

WizDocumentWebViewPage::WizDocumentWebViewPage(WizDocumentWebView* parent)
    : WizWebEnginePage(parent)
    , m_engineView(parent)
{
    Q_ASSERT(m_engineView);

    action(QWebEnginePage::Undo)->setShortcut(QKeySequence());
    action(QWebEnginePage::Redo)->setShortcut(QKeySequence());
    action(QWebEnginePage::Copy)->setShortcut(QKeySequence());
    action(QWebEnginePage::Cut)->setShortcut(QKeySequence());
    action(QWebEnginePage::Paste)->setShortcut(QKeySequence());
    action(QWebEnginePage::SelectAll)->setShortcut(QKeySequence());
}

bool WizDocumentWebViewPage::acceptNavigationRequest(const QUrl &url, QWebEnginePage::NavigationType type, bool isMainFrame)
{
    if (NavigationTypeBackForward == type || NavigationTypeReload == type)
        return false;
    //
    return WizWebEnginePage::acceptNavigationRequest(url, type, isMainFrame);
}

void WizDocumentWebViewPage::triggerAction(QWebEnginePage::WebAction typeAction, bool checked)
{
    if (typeAction == QWebEnginePage::Back || typeAction == QWebEnginePage::Forward) {
        return;
    }

    if (typeAction == QWebEnginePage::Paste) {
        if (m_engineView->onPasteCommand())
            return;
    } else if (typeAction == QWebEnginePage::Undo || typeAction == QWebEnginePage::Redo) {
        //FIXME: cannot forbid webpage short cutter key after QT5.4.2, webpage short cutter will override menubar short cutter
        Q_EMIT actionTriggered(typeAction);
        return;
    }

    WizWebEnginePage::triggerAction(typeAction, checked);

    Q_EMIT actionTriggered(typeAction);
}

void WizDocumentWebViewPage::javaScriptConsoleMessage(QWebEnginePage::JavaScriptConsoleMessageLevel level, const QString& message, int lineNumber, const QString& sourceID)
{
    Q_UNUSED(sourceID);

    qDebug() << "[Console]line: " << lineNumber << ", " << message;
}


static int nWindowIDCounter = 0;

WizDocumentWebView::WizDocumentWebView(WizExplorerApp& app, QWidget* parent)
    : AbstractDocumentEditor(parent)
    , m_app(app)
    , m_dbMgr(app.databaseManager())
    , m_currentEditorMode(modeReader)
    , m_editorGeneration(0)
    , m_bNewNote(false)
    , m_bNewNoteTitleInited(false)
    , m_bContentsChanged(false)
    , m_bInSeperateWindow(false)
    , m_nWindowID(nWindowIDCounter ++)
    , m_searchReplaceWidget(nullptr)
    , m_ignoreActiveWindowEvent(false)
{
    WizDocumentWebViewPage* page = new WizDocumentWebViewPage(this);
    setupPage(page);
    connect(page, &WizDocumentWebViewPage::linkClicked,
            this, &WizDocumentWebView::onEditorLinkClicked);

    if (m_app.userSettings().isEnableSpellCheck()) {
        QWebEngineProfile *profile = page->profile();
        profile->setSpellCheckEnabled(true);
        profile->setSpellCheckLanguages({"en-US"});
    }

    // minimum page size hint
    //setMinimumSize(400, 250);

    // only accept focus by mouse click as the best way to trigger toolbar reset
    setFocusPolicy(Qt::ClickFocus);
    setAttribute(Qt::WA_AcceptTouchEvents, false);

    // FIXME: should accept drop picture, attachment, link etc.
    setAcceptDrops(true);

    m_htmlEditorApp = new ApiWizHtmlEditorApp(this, this);
    connect(this, &WizDocumentWebView::isPersonalDocumentChanged,
        m_htmlEditorApp, &ApiWizHtmlEditorApp::isPersonalDocumentChanged);
    connect(this, &WizDocumentWebView::hasEditPermissionOnCurrentNoteChanged,
        m_htmlEditorApp, &ApiWizHtmlEditorApp::hasEditPermissionOnCurrentNoteChanged);
    connect(this, &WizDocumentWebView::canEditNoteChanged,
        m_htmlEditorApp, &ApiWizHtmlEditorApp::canEditNoteChanged);
    connect(this, &WizDocumentWebView::currentHtmlChanged,
        m_htmlEditorApp, &ApiWizHtmlEditorApp::currentHtmlChanged);
    connect(this, &WizDocumentWebView::clickingTodoCallBack,
        m_htmlEditorApp, &ApiWizHtmlEditorApp::clickingTodoCallBack);


    // refers
    qRegisterMetaType<WizEditorMode>("WizEditorMode");

    // loading and saving thread
    m_timerAutoSave.setInterval(1*60*1000); // 1 minutes
    connect(&m_timerAutoSave, SIGNAL(timeout()), SLOT(onTimerAutoSaveTimout()));

    WizMainWindow* mainWindow = qobject_cast<WizMainWindow*>(m_app.mainWindow());
    addObjectToJavaScriptClient("WizExplorerApp", mainWindow->publicAPIsObject());
    addObjectToJavaScriptClient("WizQtEditor", m_htmlEditorApp);

    connect(this, SIGNAL(loadFinishedEx(bool)), SLOT(onEditorLoadFinished(bool)));
    connect(view()->titleBar(), SIGNAL(onViewMindMap(bool)), SLOT(onViewMindMap(bool)));

}

WizDocumentWebView::~WizDocumentWebView()
{
}

void WizDocumentWebView::setupWebActions()
{
    WizWebEngineView::setupWebActions();

    // Add "Save Note" action.
    QAction* action = new QAction(tr("Save Note"), this);
    action->setShortcut(QKeySequence::Save);
    connect(action, &QAction::triggered, this, &WizDocumentWebView::onActionSaveTriggered);
    addAction(action);

    // reload
    connect(pageAction(QWebEnginePage::Reload), &QAction::triggered, 
            this, &WizDocumentWebView::handleReloadTriggered, Qt::UniqueConnection);

    // Open temp file location
    connect(viewAction(OpenTempFileLocation), &QAction::triggered, [this]() {
        QUrl tmpfileFolder = page()->url().adjusted(QUrl::RemoveFilename);
        QDesktopServices::openUrl(tmpfileFolder);
    });
}

WizDocumentWebViewPage* WizDocumentWebView::getPage() {
    return qobject_cast<WizDocumentWebViewPage*>(page());
}

static QString wizGenStandardMarkdownImageFileName(const QString& strRawExt)
{
    QString strExt = strRawExt.toLower();
    strExt.remove(QRegExp("[^a-z0-9]"));
    if (strExt.isEmpty())
        strExt = "png";
    else if (strExt == "jpeg")
        strExt = "jpg";

    const QString strTs = QDateTime::currentDateTime().toString("yyyyMMdd_HHmmss");
    const QByteArray seed = (strTs + ":" + WizGenGUIDLowerCaseLetterOnly()).toUtf8();
    const QString strShortHash = QString::fromLatin1(
                QCryptographicHash::hash(seed, QCryptographicHash::Sha256).toHex().left(6));
    return QString("img_%1_%2.%3").arg(strTs, strShortHash, strExt);
}

static QString wizCopyMarkdownImageFile(const QString& strSourceFile, const QString& strResourcePath)
{
    QFileInfo info(strSourceFile);
    if (!info.exists() || !info.isFile() || info.size() <= 0)
        return QString();

    const QString strFileName = wizGenStandardMarkdownImageFileName(info.suffix());
    const QString strDestFile = strResourcePath + strFileName;
    if (!QFile::copy(strSourceFile, strDestFile))
    {
        TOLOG1("ERROR: Can't copy markdown pasted image to file: %1", strDestFile);
        return QString();
    }
    QFile::setPermissions(strDestFile,
                          QFile::ReadOwner | QFile::WriteOwner |
                          QFile::ReadUser | QFile::WriteUser |
                          QFile::ReadGroup | QFile::ReadOther);
    return QString("index_files/") + strFileName;
}

static QString wizSaveClipboardImageToResources(const QImage& image, const QString& strResourcePath)
{
    if (image.isNull())
        return QString();
    const QString strFileName = wizGenStandardMarkdownImageFileName("png");
    const QString strDestFile = strResourcePath + strFileName;
    if (!image.save(strDestFile))
    {
        TOLOG1("ERROR: Can't save clipboard image to file: %1", strDestFile);
        return QString();
    }
    return QString("index_files/") + strFileName;
}

bool WizDocumentWebView::isMarkdownEditing() const
{
    WizDocumentView* documentView = view();
    return documentView && WizIsMarkdownNote(documentView->note()) &&
            (m_currentEditorMode == modeEditor || m_currentEditorMode == modeSplit);
}

void WizDocumentWebView::insertMarkdownImage(const QString& strRelativePath)
{
    if (strRelativePath.isEmpty())
        return;

    QJsonArray args;
    args.append(strRelativePath);
    const QString strJson = QString::fromUtf8(QJsonDocument(args).toJson(QJsonDocument::Compact));
    const QString strScript = QString(
                "window.WizSplitView && typeof WizSplitView.insertMarkdownImage === 'function' && "
                "WizSplitView.insertMarkdownImage((%1)[0]);").arg(strJson);
    page()->runJavaScript(strScript, [this](const QVariant& vInserted) {
        if (vInserted.toBool())
            setModified(true);
    });
}

bool WizDocumentWebView::onPasteCommand()
{
    QClipboard* clip = QApplication::clipboard();
    Q_ASSERT(clip);

    if (isEditing())
    {
        const QMimeData *mimeData = clip->mimeData();
        const bool markdownEditing = isMarkdownEditing();
        qDebug() << "Clipboard MIME Data has formats: " << mimeData->formats();
        // On MacOS: copying files will result in "text/uri-list", "text/plain", "application/x-qt-image" formats.
        // So, we should test `hasUrls()` before `hasImage()`.
        if (mimeData->hasUrls()) {
            int nAccepted = 0;

            QList<QUrl> urls = mimeData->urls();
            QList<QUrl>::const_iterator it;
            for (it = urls.constBegin(); it != urls.constEnd(); it++) {
                QUrl url = *it;
                if (markdownEditing && url.isLocalFile())
                {
                    QString strFileName = url.toLocalFile();
#ifdef Q_OS_MAC
                    if (wizIsYosemiteFilePath(strFileName))
                    {
                        strFileName = wizConvertYosemiteFilePathToNormalPath(strFileName);
                    }
#endif
                    QFileInfo info(strFileName);
                    QList<QByteArray> imageFormats = QImageReader::supportedImageFormats();
                    if (info.exists() && info.isFile() && info.size() > 0 &&
                        imageFormats.contains(info.suffix().toLower().toUtf8()))
                    {
                        const QString strRelativePath =
                                wizCopyMarkdownImageFile(strFileName, noteResourcesPath());
                        if (!strRelativePath.isEmpty())
                        {
                            insertMarkdownImage(strRelativePath);
                            nAccepted++;
                        }
                        continue;
                    }
                }
                if (acceptUrlAsAttachment(url))
                    nAccepted++;
            }

            return nAccepted > 0;
        } else if (mimeData->hasImage()) {
            if (markdownEditing)
            {
                const QString strRelativePath =
                        wizSaveClipboardImageToResources(clip->image(), noteResourcesPath());
                if (strRelativePath.isEmpty())
                    return false;
                insertMarkdownImage(strRelativePath);
                return true;
            }
            // save clipboard image to
            QString strImagePath = noteResourcesPath();
            CString strFileName = strImagePath + WizIntToStr(WizGetTickCount()) + ".png";
            if (!clip->image().save(strFileName)) {
                TOLOG("ERROR: Can't save clipboard image to file");
                return false;
            }

            QString strHtml;
            if (!WizImage2Html(strFileName, strHtml, strImagePath))
                return false;

            editorCommandExecuteInsertHtml(strHtml, true);

            return true;
        }

    }

    return false;
}

void WizDocumentWebView::inputMethodEvent(QInputMethodEvent* event)
{
    // On X windows, fcitx flick while preediting, only update while webview end process.
    // maybe it's a QT-BUG?
#ifdef Q_OS_LINUX
    setUpdatesEnabled(false);
    //QWebView::inputMethodEvent(event);
    setUpdatesEnabled(true);
#else
    QWebEngineView::inputMethodEvent(event);
#endif

#ifdef Q_OS_MAC
    /*
    /// comment below code, for move cursor will cause extrem high cpu, made input stop
    //int nLength = 0;
    int nOffset = 0;
    for (int i = 0; i < event->attributes().size(); i++) {
        const QInputMethodEvent::Attribute& a = event->attributes().at(i);
        if (a.type == QInputMethodEvent::Cursor) {
            //nLength = a.length;
            nOffset = a.start;
            break;
        }
    }

    // Move cursor
    // because every time input method event triggered, old preedit text will be
    // deleted and the new one inserted, this action made cursor restore to the
    // beginning of the input context, move it as far as offset indicated after
    // default implementation should correct this issue!!!
    for (int i = 0; i < nOffset; i++) {
        page()->triggerAction(QWebPage::MoveToNextChar);
    }
    */
#endif // Q_OS_MAC
}

/**
 * @brief Save current note when action_save triggered.
 * 
 */
void WizDocumentWebView::onActionSaveTriggered()
{
    trySaveDocument(view()->note(), false, [=](const QVariant&){});
}

void WizDocumentWebView::keyPressEvent(QKeyEvent* event)
{
    // WARNING!!
    // Because of unknown bugs, QKeyEvent cannot be passed to the QWebEngineView 
    // which is child of QTabWidget. This problem also appeared in official example:
    // Qt5.11.1/Examples/Qt-5.11.1/webenginewidgets/simplebrowser

    // special cases process
    if (event->key() == Qt::Key_Escape)
    {
        // Esc returns an editing note (including split view) to reading mode.
        if (view()->isEditing())
            view()->setEditorMode(modeReader);
        // FIXME: press esc will insert space at cursor if not clear focus
        clearFocus();
        return;
    }
    else if (event->key() == Qt::Key_S
             && event->modifiers() == Qt::ControlModifier)
    {
        trySaveDocument(view()->note(), false, [=](const QVariant&){});
        return;
    }
#if QT_VERSION >= 0x050402
//    else if (event->modifiers() == Qt::ControlModifier)
//    {
//        return;
//    }
    //FIXME: cannot use global save button after QT5.4.2 
    else if (event->key() == Qt::Key_V && event->modifiers() == Qt::ControlModifier)
    {
        WizGetAnalyzer().logAction("paste");

        triggerPageAction(QWebEnginePage::Paste);
        return;
    }
#endif
#if QT_VERSION < 0x050000
    #ifdef Q_OS_MAC
    else if (event->key() == Qt::Key_Z)
    {
        //Ctrl+Shift+Z,  shortcut for redo can't catch by actions in QT4
        Qt::KeyboardModifiers keyMod = QApplication::keyboardModifiers();
        bool isSHIFT = keyMod.testFlag(Qt::ShiftModifier);
        bool isCTRL = keyMod.testFlag(Qt::ControlModifier);
        if (isCTRL && isSHIFT) {
            redo();
            return;
        } else if (isCTRL && !isSHIFT) {
            undo();
            return;
        }
    }
    #endif

#endif


#ifdef Q_OS_LINUX
    setUpdatesEnabled(false);
    //QWebView::keyPressEvent(event);
    setUpdatesEnabled(true);
#else

    QWebEngineView::keyPressEvent(event);
#endif

    if (event->key() == Qt::Key_Enter || event->key() == Qt::Key_Return) {
        tryResetTitle();
    }

    emit updateEditorToolBarRequest();
}

void WizDocumentWebView::mousePressEvent(QMouseEvent* event)
{
    QWebEngineView::mousePressEvent(event);
    emit updateEditorToolBarRequest();
}

void WizDocumentWebView::focusInEvent(QFocusEvent *event)
{
    if (isEditing()) {
        Q_EMIT focusIn();
    }

    QWebEngineView::focusInEvent(event);
}

void WizDocumentWebView::focusOutEvent(QFocusEvent *event)
{
    // because qt will clear focus when context menu popup, we need keep focus there.
    if (event->reason() == Qt::PopupFocusReason)
    {
        return;
    }
    else if (m_ignoreActiveWindowEvent && event->reason() == Qt::ActiveWindowFocusReason)
    {
        //NOTE:when display CWizTipsWidget will let editor lose focus, then tips on toolbar disappear
        // use ignore produced ActiveWindowFocusReason when display tips to display tips
        return;
    }

    Q_EMIT focusOut();
    QWebEngineView::focusOutEvent(event);
}

void WizDocumentWebView::hideEvent(QHideEvent *event)
{
    if (m_searchReplaceWidget)
        m_searchReplaceWidget->hide();
    WizWebEngineView::hideEvent(event);
}

/**
 * @brief handle right menu event
 * 
 * @param event 
 */
void WizDocumentWebView::contextMenuEvent(QContextMenuEvent *event)
{
    if (isEditing()) {
        // Edit mode
        showContextMenu(mapToGlobal(event->pos()));
    } else {
        // Read mode
        createReadModeContextMenu(event);
    }
}

/**
 * @brief generate right menu under read pattern
 * 
 */
void WizDocumentWebView::createReadModeContextMenu(QContextMenuEvent *event)
{
    QMenu *menu = createStandardContextMenu();
    const QList<QAction *> actions = menu->actions();

    // remove back & forward actions
    auto backAction = std::find_if(actions.cbegin(), actions.cend(), [=](QAction * ac){
        return (ac->text() == "&Back" || ac->iconText() == "Back");
    });
    if (backAction != actions.cend()) {
        menu->removeAction(*backAction);
    }
    auto forwardAction = std::find_if(actions.cbegin(), actions.cend(), [=](QAction * ac){
        return (ac->text() == "&Forward" || ac->iconText() == "Forward");
    });
    if (forwardAction != actions.cend()) {
        menu->removeAction(*forwardAction);
    }

    // handle open location of document
    if(page()->url().isLocalFile()) {
        auto inspectElement = std::find(actions.cbegin(), actions.cend(), page()->action(QWebEnginePage::InspectElement));
        QAction *before(inspectElement == actions.cend() ? viewAction(OpenDevTools) : *inspectElement);
        menu->insertAction(before, viewAction(OpenTempFileLocation));
    }

    menu->popup(event->globalPos());
}

void WizDocumentWebView::handleReloadTriggered()
{
    reloadNoteData(view()->note());
}

void WizDocumentWebView::discardChanges()
{
    ++m_editorGeneration;
    isModified([=](bool modified){
        // Close rich text editor
        enableEditor(modeReader);
        m_currentEditorMode = modeReader;
        // Stop auto save
        m_timerAutoSave.stop();
        // Reload document if necessary
        if (modified)
            reloadNoteData(view()->note());
    });
}

void WizDocumentWebView::dragEnterEvent(QDragEnterEvent *event)
{
    if (!isEditing())
        return;

    int nAccepted = 0;
    if (event->mimeData()->hasUrls()) {
        QList<QUrl> li = event->mimeData()->urls();
        QList<QUrl>::const_iterator it;
        for (it = li.begin(); it != li.end(); it++) {
            QUrl url = *it;
            if (url.toString().startsWith("file:///")) {
                nAccepted++;
            }
        }

        if (nAccepted == li.size()) {
            event->acceptProposedAction();
        }
    } else if (event->mimeData()->hasFormat(WIZNOTE_MIMEFORMAT_DOCUMENTS)) {
        if (!event->mimeData()->data(WIZNOTE_MIMEFORMAT_DOCUMENTS).isEmpty()) {
            setFocus();
            event->acceptProposedAction();
        }
    }
}

void WizDocumentWebView::dragMoveEvent(QDragMoveEvent* event)
{
    if (event->mimeData()->hasFormat(WIZNOTE_MIMEFORMAT_DOCUMENTS)) {
            if (!event->mimeData()->data(WIZNOTE_MIMEFORMAT_DOCUMENTS).isEmpty()) {
                setFocus();
                event->acceptProposedAction();
            }
    }
}

void WizDocumentWebView::onActionTriggered(QWebEnginePage::WebAction act)
{
    // webpage will override menubar short cutter after qt5.4.2, and cannot avoid this action, some operation (undo, redo et.) need operat by editer
    // need webpage feedback operation to webview to operate
    if (act == QWebEnginePage::Paste)
    {
        tryResetTitle();
    }
    else if (QWebEnginePage::Undo == act)
    {
        //WizGetAnalyzer().LogAction("Undo");
        undo();
    }
    else if (QWebEnginePage::Redo == act)
    {
        //WizGetAnalyzer().LogAction("Redo");
        redo();
    }
}

void WizDocumentWebView::tryResetTitle()
{
    if (m_bNewNoteTitleInited)
        return;

    // if note already modified, maybe title changed by use manuallly
    if (view()->note().tCreated.secsTo(view()->note().tModified) != 0)
        return;

    //
    QPointer<WizDocumentWebView> self(this);
    page()->toPlainText([self](const QString& text){
        if (!self)
            return;
        WizDocumentView* documentView = self->view();
        if (!documentView)
            return;
        const WIZDOCUMENTDATA doc = documentView->note();
        const QString noteType = WizGetNoteType(doc);
        const bool isMarkdown = WizIsMarkdownNote(doc);
        const QStringList markdownSuffixes = {"markdown", "md", "mj"};
        auto findMarkdownSuffix = [&markdownSuffixes](const QString& title) -> QString {
            const QString lowerTitle = title.toLower();
            for (const QString& suffix : markdownSuffixes) {
                if (lowerTitle.endsWith("." + suffix))
                    return title.right(suffix.length() + 1);
            }
            return QString();
        };

        QString titleSource = text.left(128);
        if (isMarkdown) {
            int pos = 0;
            while (pos < titleSource.size() && titleSource.at(pos).isSpace())
                ++pos;
            int hashes = 0;
            while (pos + hashes < titleSource.size() && titleSource.at(pos + hashes) == '#' && hashes < 6)
                ++hashes;
            if (hashes > 0 && pos + hashes < titleSource.size() && titleSource.at(pos + hashes).isSpace()) {
                pos += hashes;
                while (pos < titleSource.size() && titleSource.at(pos) != '\n'
                       && titleSource.at(pos) != '\r' && titleSource.at(pos).isSpace())
                    ++pos;
                titleSource.remove(0, pos);
                if (!titleSource.contains('\n') && !titleSource.contains('\r'))
                    titleSource += '\n';
            }
        }

        QString strTitle = WizStr2Title(titleSource);
        if (strTitle.isEmpty())
            return;

        QString suffix = findMarkdownSuffix(doc.strTitle);
        if (isMarkdown) {
            if (suffix.isEmpty())
                suffix = noteType == "mathjax" ? QStringLiteral(".mj") : QStringLiteral(".md");
            if (findMarkdownSuffix(strTitle).isEmpty())
                strTitle += suffix;
        } else if (!suffix.isEmpty() && !strTitle.endsWith(suffix, Qt::CaseInsensitive)) {
            // Keep the original title suffix even when the note is not a
            // Markdown-typed note (for example an outline note titled *.md).
            strTitle += suffix;
        }

        documentView->resetTitle(strTitle);
        //
        self->m_bNewNoteTitleInited = true;
    });
}

bool WizDocumentWebView::acceptUrlAsAttachment(const QUrl &url)
{
    //paste image file as images, add attachment for other file
    QString strFileName = url.toLocalFile();

#ifdef Q_OS_MAC
    if (wizIsYosemiteFilePath(strFileName))
    {
        strFileName = wizConvertYosemiteFilePathToNormalPath(strFileName);
    }
#endif

    QFileInfo info(strFileName);

    //FIXME: //TODO: should merged with add attachment in attachment list
    if (info.size() == 0) {
        WizMessageBox::warning(nullptr, tr("Info"),
            tr("Can not add a 0 bit size file as attachment! File name : ' %1 '").arg(strFileName));
        return false;
    } else if (info.isBundle()) {
        WizMessageBox::warning(nullptr, tr("Info"),
            tr("Can not add a bundle file as attachment! File name : ' %1 '").arg(strFileName));
        return false;
    }

    QList<QByteArray> imageFormats = QImageReader::supportedImageFormats();
    if (imageFormats.contains(info.suffix().toLower().toUtf8())) {
        QString strHtml;
        if (WizImage2Html(strFileName, strHtml, noteResourcesPath())) {
            editorCommandExecuteInsertHtml(strHtml, true);
            return true;
        }
    }
    else {
        WIZDOCUMENTDATA doc = view()->note();
        WizDatabase& db = m_dbMgr.db(doc.strKbGUID);
        WIZDOCUMENTATTACHMENTDATA data;
        data.strKbGUID = doc.strKbGUID; // needed by under layer
        if (!db.addAttachment(doc, strFileName, data))
        {
            TOLOG1("[drop] add attachment failed %1", strFileName);
            return false;
        }
        addAttachmentThumbnail(strFileName, data.strGUID);
        return true;
    }
}

void WizDocumentWebView::dropEvent(QDropEvent* event)
{
    const QMimeData* mimeData = event->mimeData();

    int nAccepted = 0;
    if (mimeData->hasUrls())
    {
        QList<QUrl> li = mimeData->urls();
        QList<QUrl>::const_iterator it;
        for (it = li.constBegin(); it != li.constEnd(); it++) {
            QUrl url = *it;
            if (acceptUrlAsAttachment(url))
                nAccepted++;
        }
    }
    else if (mimeData->hasFormat(WIZNOTE_MIMEFORMAT_DOCUMENTS))
    {
        QString strData(mimeData->data(WIZNOTE_MIMEFORMAT_DOCUMENTS));
        if (!strData.isEmpty())
        {
            QString strLinkHtml;
            QStringList doclist = strData.split(';');
            foreach (QString doc, doclist) {
                QStringList docIds = doc.split(':');
                if (docIds.count() == 2)
                {
                    WIZDOCUMENTDATA document;
                    WizDatabase& db = m_dbMgr.db(docIds.first());
                    if (db.documentFromGuid(docIds.last(), document))
                    {
                        QString strHtml, strLink;
                        WizNoteToHtmlLink(document, strHtml, strLink);
                        strLinkHtml += "<span>&nbsp;" + strHtml + "&nbsp;</span>";
                    }
                }
            }

            editorCommandExecuteInsertHtml(strLinkHtml, false);

            nAccepted ++;
        }
    }

    if (nAccepted > 0) {
        event->accept();
        trySaveDocument(view()->note(), false, [=](const QVariant&){});
    }
}

WizDocumentView* WizDocumentWebView::view() const
{
    QWidget* pParent = parentWidget();
    while(pParent) {
        if (WizDocumentView* view = dynamic_cast<WizDocumentView*>(pParent)) {
            return view;
        }

        pParent = pParent->parentWidget();
    }

    return 0;
}

void WizDocumentWebView::clear()
{
    load(QUrl("about:blank"));
}

void WizDocumentWebView::onTimerAutoSaveTimout()
{
    m_isAutoSaving = true;
    trySaveDocument(view()->note(), false, [=](const QVariant&){});
    m_isAutoSaving = false;
}

void WizDocumentWebView::onTitleEdited(QString strTitle)
{
    emit titleEdited(view(), strTitle);
    WizMainWindow* mainWindow = qobject_cast<WizMainWindow*>(m_app.mainWindow());
    mainWindow->titleChanged();
    //
    WIZDOCUMENTDATA document = view()->note();
    document.strTitle = strTitle;
    // Only sync when contents unchanged. If contents changed would sync after document saved.
    isModified([=](bool modified){

        if (modified)
        {
            WizMainWindow* mainWindow = qobject_cast<WizMainWindow*>(m_app.mainWindow());
            mainWindow->quickSyncKb(document.strKbGUID);
        }
    });
}

void WizDocumentWebView::onDocumentReady(const QString kbGUID, const QString strGUID, const QString strFileName, WizEditorMode editorMode)
{
    const auto &note = view()->note();
    if (note.strKbGUID != kbGUID || note.strGUID != strGUID)
        return;

    m_mapFile.insert(strGUID, strFileName);

    WIZDOCUMENTDATA doc;
    if (!m_dbMgr.db(kbGUID).documentFromGuid(strGUID, doc))
        return;

    loadDocumentInWeb(editorMode);
}

void WizDocumentWebView::onDocumentSaved(const QString kbGUID, const QString strGUID, bool ok, QObject *requester)
{
    const auto &note = view()->note();
    if (requester != this || note.strKbGUID != kbGUID || note.strGUID != strGUID)
        return;

    if (!ok)
    {
        TOLOG("Save document failed");
    }

    view()->sendDocumentSavedSignal(strGUID, kbGUID);

    WizMainWindow* mainWindow = qobject_cast<WizMainWindow*>(m_app.mainWindow());
    mainWindow->quickSyncKb(kbGUID);
}

void WizDocumentWebView::viewDocument(const WIZDOCUMENTDATA& doc, WizEditorMode editorMode)
{
    // set data
    // FIXME: not very well to decide a file is new through create time
    qint64 seconds = doc.tCreated.secsTo(QDateTime::currentDateTime());
    m_bNewNote = (seconds >= 0 && seconds <= 1) ? true : false;
    m_bNewNoteTitleInited = m_bNewNote ? false : true;
    ++m_editorGeneration;
    //
    setModified(false);

    // ask extract and load
    Q_EMIT loadDocumentRequested(doc, editorMode);
}

void WizDocumentWebView::reloadNoteData(const WIZDOCUMENTDATA& data)
{
    Q_ASSERT(!data.strGUID.isEmpty());

    // reset only if user not in editing mode
    if (isEditing() && hasFocus())
        return;

    // reload may triggered when update from server or locally reflected by modify
    Q_EMIT loadDocumentRequested(data, m_currentEditorMode);
}


void WizDocumentWebView::setNoteTitleInited(bool inited)
{
    m_bNewNoteTitleInited = inited;
}

void WizDocumentWebView::setInSeperateWindow(bool inSeperateWindow)
{
    m_bInSeperateWindow = inSeperateWindow;
}

bool WizDocumentWebView::isInSeperateWindow() const
{
    return m_bInSeperateWindow;
}

QString WizDocumentWebView::documentTitle()
{
    return view()->note().strTitle;
}

void WizDocumentWebView::replaceDefaultCss(QString& strHtml)
{
    QString strFileName = Utils::WizPathResolve::resourcesPath() + "files/wizeditor/default.css";
    QFile f(strFileName);
    if (!f.open(QIODevice::ReadOnly)) {
        qDebug() << "[Editor]Failed to get default css code";
        return;
    }

    QString strCss;
    if (!WizLoadUnicodeTextFromFile(strFileName, strCss))
        return;

    QString strFont = m_app.userSettings().defaultFontFamily();
    int nSize = m_app.userSettings().defaultFontSize();
    QString lineHeight = m_app.userSettings().editorLineHeight();
    QString paraSpacing = m_app.userSettings().editorParaSpacing();
    QString pagePadding = m_app.userSettings().editorPagePadding();
    QString backgroundColor = m_app.userSettings().editorBackgroundColor();

    strCss.replace("/*default-font-family*/", QString("font-family:%1;").arg(strFont));
    strCss.replace("/*default-font-size*/", QString("font-size:%1px;").arg(nSize));

    if (backgroundColor.isEmpty())
    {
        backgroundColor = m_bInSeperateWindow ? "#F5F5F5" : "#FFFFFF";
    }

    strCss.replace("/*default-line-height*/", QString("line-height:%1;").arg(lineHeight));
    strCss.replace("/*default-para-spacing*/", QString("margin-top:%1px; margin-bottom:%1px").arg(paraSpacing));
    strCss.replace("/*default-page-padding*/", QString("padding-left:%1px; padding-right:%1px;").arg(pagePadding));
    strCss.replace("/*default-background-color*/", QString("background-color:%1;").arg(backgroundColor));

    const QString customCssId("wiz_custom_css");

    WizHtmlRemoveStyle(strHtml, customCssId);
    WizHtmlInsertStyle(strHtml, customCssId, strCss);
}

void WizDocumentWebView::editorResetFont()
{
    WIZDOCUMENTDATA data = view()->note();
    trySaveDocument(data, false, [=](const QVariant& vRet){
        //
        reloadNoteData(data);
    });
}

void WizDocumentWebView::editorResetSpellCheck()
{
    QWebEngineProfile *profile = page()->profile();
    if (m_app.userSettings().isEnableSpellCheck()) {
        profile->setSpellCheckEnabled(true);
        profile->setSpellCheckLanguages({"en-US"});
    } else {
        profile->setSpellCheckEnabled(false);
    }
}

void WizDocumentWebView::applyGfmCompatMode(bool enabled)
{
    QString strScript = QString("window.__wizGfmMode=%1;").arg(enabled ? "true" : "false");
    if (m_currentEditorMode == modeSplit) {
        strScript += "if(window.WizSplitView&&typeof window.WizSplitView.refresh==='function'){window.WizSplitView.refresh();}";
    }
    page()->runJavaScript(strScript);
    if (m_currentEditorMode == modeReader) {
        WizDocumentView* v = view();
        if (v && !v->note().strGUID.isEmpty()) {
            reloadNoteData(v->note());
        }
    }
}


void WizDocumentWebView::editorFocus()
{
    page()->runJavaScript("WizEditor.focus();");
    emit focusIn();
}

/**
 * @brief open native rich text edit
 * @param enalbe
 */
void WizDocumentWebView::enableEditor(WizEditorMode mode)
{
    const QString markdownFlag =
            QString("window.__wizMarkdownEditing=%1;")
                    .arg((mode != modeReader && view() && WizIsMarkdownNote(view()->note()))
                                 ? "true" : "false");
    if (mode != modeReader)
    {
        if (mode == modeSplit)
            page()->runJavaScript(markdownFlag +
                                  "window.__wizSplitModeTarget='split';"
                                  "WizEditor.on(function(){if(window.__wizSplitModeTarget==='split'&&window.WizSplitView) WizSplitView.start();});"
                                  "if(window.WizSplitView) WizSplitView.start();");
        else
            page()->runJavaScript(markdownFlag +
                                  "window.__wizSplitModeTarget='editor';"
                                  "WizEditor.on(function(){if(window.__wizSplitModeTarget==='editor'&&window.WizSplitView) WizSplitView.ensureEscapeHandler();});"
                                  "if(window.WizSplitView){WizSplitView.ensureEscapeHandler();WizSplitView.stop();}");
        setFocus();
    }
    else
    {
        QString code = markdownFlag + QString("window.__wizSplitModeTarget='reader';"
                               "if(window.WizSplitView) WizSplitView.stop();"
                               "WizEditor.off({reader: {type:'%1'}});").arg(getNoteType());
        //
        page()->runJavaScript(code);
        //
        clearFocus();
    }
}

void WizDocumentWebView::setIgnoreActiveWindowEvent(bool igoreEvent)
{
    m_ignoreActiveWindowEvent = igoreEvent;
}

bool WizDocumentWebView::evaluateJavaScript(const QString& js)
{
    page()->runJavaScript(js);
    return true;
}


void WizDocumentWebView::on_insertCommentToNote_request(const QString& docGUID, const QString& comment)
{
    if (docGUID != view()->note().strGUID)
        return;

    if (!isEditing() && WizIsMarkdownNote(view()->note()))
    {
        WizMessageBox::information(this, tr("Info"), tr("Do not support insert comment into markdown note."));
        return;
    }
    //
    // beblow should optimize, for template style note, insert position should not be the front
    if (isEditing())
    {
        QString htmlBody = "<div>" + comment + "</div><hr>";
        htmlBody.replace("\n", "<br>");
        htmlBody.replace("'", "&#39;");
        //
        QString code = QString("var objDiv = document.createElement('div');objDiv.innerHTML= unescape('%1');"
                               "var first=document.body.firstChild;document.body.insertBefore(objDiv,first);").arg(htmlBody);
        //
        page()->runJavaScript(code);
        //
        saveEditingViewDocument(view()->note(), true, [=](const QVariant &){});

    }
    else
    {
        QString commentsText = QUrl::fromPercentEncoding(comment.toUtf8());
        QString commentsHtml = ::WizText2Html(commentsText);
        //
        QString documentGuid = docGUID;
        QString kbGuid = view()->note().strKbGUID;
        //
        ::WizExecutingActionDialog::executeAction(QObject::tr("Saving comments..."), WIZ_THREAD_DEFAULT, [=]{
            //
            WizDatabase& db = m_dbMgr.db(kbGuid);
            //
            WIZDOCUMENTDATA doc;
            if (!db.documentFromGuid(documentGuid, doc))
                return;
            //
            QString strTempPath = ::Utils::WizPathResolve::tempPath() + WizGenGUIDLowerCaseLetterOnly() + "/";
            ::WizEnsurePathExists(strTempPath);
            //
            if (!db.documentToHtmlFile(doc, strTempPath))
                return;
            //
            QString htmlFileName = strTempPath + "index.html";
            if (!QFileInfo::exists(htmlFileName))
                return;
            //
            QString html;
            if (!WizLoadUnicodeTextFromFile(htmlFileName, html))
                return;
            //
            WizHtmlInsertHtmlBeforeAllBodyChildren(html, commentsHtml);
            //
            if (!::WizSaveUnicodeTextToUtf8File(htmlFileName, html, true))
                return;
            //
            db.updateDocumentDataWithFolder(doc, strTempPath, true);
        });
    }
}

void WizDocumentWebView::setWindowVisibleOnScreenShot(bool bVisible)
{
    WizMainWindow* mainWindow = qobject_cast<WizMainWindow *>(m_app.mainWindow());
    if (mainWindow)
    {
        bVisible ? mainWindow->show() : mainWindow->hide();
    }
}

QString WizDocumentWebView::noteResourcesPath()
{
    Q_ASSERT(!m_strNoteHtmlFileName.isEmpty());
    if (m_strNoteHtmlFileName.isEmpty())
        return QString();
    //
    QString path = Utils::WizMisc::extractFilePath(m_strNoteHtmlFileName);
    path += "index_files/";
    Utils::WizMisc::ensurePathExists(path);
    //
    return path;
}

void WizDocumentWebView::insertImage(const QString& strFileName)
{
    QString strHtml;
    if (WizImage2Html(strFileName, strHtml, noteResourcesPath())) {
        editorCommandExecuteInsertHtml(strHtml, true);
    }
}


void WizDocumentWebView::addAttachmentThumbnail(const QString strFile, const QString& strGuid)
{
    QImage img;
    qreal scale = 2;
    ::WizCreateThumbnailForAttachment(img, strFile, QSize(32, 32), scale);
    QString strDestFile = Utils::WizPathResolve::tempPath() + WizGenGUIDLowerCaseLetterOnly() + ".png";
    img.save(strDestFile, "PNG");
    QString strLink = QString("wiz://open_attachment?guid=%1").arg(strGuid);
    QSize szImg = img.size();
    QString strHtml = WizGetImageHtmlLabelWithLink(strDestFile, szImg / scale, strLink);
    editorCommandExecuteInsertHtml(strHtml, true);
}

QString WizDocumentWebView::getNoteType()
{
    return WizGetNoteType(view()->note());
}

bool WizDocumentWebView::isOutline() const
{
    const WIZDOCUMENTDATA& doc = view()->note();
    return doc.strType == "outline";
}

QString WizDocumentWebView::getHighlightKeywords()
{
    const WIZDOCUMENTDATAEX& doc = view()->note();
    CWizStdStringArray texts;
    texts.push_back(doc.strHighlightText);
    texts.push_back(doc.strHighlightTitle);
    //
    std::set<QString> lowerCaseKeywords;
    std::set<QString> keywords;
    for (auto it : texts)
    {
        QString text = it;
        int begin = 0;
        while (true) {
            int start = text.indexOf("<em>",  begin);
            if (start == -1)
                break;
            start += 4;
            int end = text.indexOf("</em>", start);
            if (end == -1)
                break;
            //
            QString keyword = text.mid(start, end - start);
            QString lower = keyword.toLower();
            if (lowerCaseKeywords.find(lower) == lowerCaseKeywords.end())
            {
                lowerCaseKeywords.insert(lower);
                keywords.insert("'" + keyword + "'");
            }
            //
            begin = end + 5;
        }
    }
    //
    CWizStdStringArray arr;
    arr.assign(keywords.begin(), keywords.end());
    //
    CString ret;
    ::WizStringArrayToText(arr, ret, ",");
    return ret;
}


void WizDocumentWebView::onEditorLoadFinished(bool ok)
{
    if (!ok)
        return;
    //
    QString resPath = Utils::WizPathResolve::resourcesPath() + "files/";
    QString editorPath = resPath + "wizeditor/";
    QString lang = "zh-cn";
    QString userGUID = m_dbMgr.db().getUserGuid();
    QString userAlias = m_dbMgr.db().getUserAlias();
    //
    const WIZDOCUMENTDATAEX& doc = view()->note();
    bool ignoreTable = doc.strURL.startsWith("http");
    //
    QString noteType = getNoteType();
    QString keywords = getHighlightKeywords();
    const bool markdownEditing = isEditing() && WizIsMarkdownNote(doc);
    // Initialize rich text editor
    QString strCode = "(async function(){\n";
    strCode += QString("window.__wizMarkdownEditing=%1;").arg(markdownEditing ? "true" : "false");
    strCode += QString("window.__wizGfmMode=%1;").arg(m_app.userSettings().isEnableGfmCompatMode() ? "true" : "false");
    strCode += WizFormatString6("await WizEditorInit(\"%1\", \"%2\", \"%3\", \"%4\", %5, \"%6\", false);",
                                       editorPath, lang, userGUID, userAlias,
                                       ignoreTable ? "true" : "false",
                                       noteType);
    if (isEditing()) {
        // Open rich text editor when doc is in edit mode
        if (m_currentEditorMode == modeSplit)
            strCode += "window.__wizSplitModeTarget='split';"
                       "WizEditor.on(function(){if(window.__wizSplitModeTarget==='split'&&window.WizSplitView) WizSplitView.start();});"
                       "if(window.WizSplitView) WizSplitView.start();";
        else
            strCode += "window.__wizSplitModeTarget='editor';"
                       "WizEditor.on(function(){if(window.__wizSplitModeTarget==='editor'&&window.WizSplitView) WizSplitView.ensureEscapeHandler();});"
                       "if(window.WizSplitView){WizSplitView.ensureEscapeHandler();WizSplitView.stop();}";
    } else {
        strCode += "window.__wizSplitModeTarget='reader';"
                   "if(window.WizSplitView) WizSplitView.stop();";
        // Close rich text editor when doc is in read mode
        if (keywords.isEmpty()) {
            strCode += "WizEditor.off();";
        } else {
            // When user open document in search results, highlit key words
            QString strCodeMarkdown = QString("WizEditor.off(null, function(){\n\
                WizReader.highlight.on([%1]);\nconsole.log('highlight');\n\
            });").arg(keywords);
            QString strCodeCommon = "await new Promise( (resolve, reject) => {"
                "WizEditor.off(null, () => {"
                    "resolve();"
                "});"
            "});";
            // It's hard to determine when markdown document has rendered.
            // So, keywords highlight in scroll bar is only available for 
            // common document. 
            if (noteType == "common") {
                strCode += strCodeCommon;
            } else {
                strCode += strCodeMarkdown;
            }
        }
    }
    strCode += "\n})()";
    page()->runJavaScript(strCode, [=](const QVariant &v) {
        if (!keywords.isEmpty()) {
            if (noteType == "common") {
                //FIXME: This is not the best way, it needs the keyword in search line
                QString word = keywords.split(",").first()
                                    .section("'", 0, 0, QString::SectionSkipEmpty);
                findText(word);
            }
        }
    });
    // Notify all plugins
    JSPluginManager::instance().handleDocumentChanged();
}

/**
 * @brief handle click event on note page hyperlink
 * @param url
 * @param navigationType
 * @param isMainFrame
 * @param page
 */
void WizDocumentWebView::onEditorLinkClicked(QUrl url, QWebEnginePage::NavigationType navigationType, bool isMainFrame, WizWebEnginePage* page)
{
    if (!isMainFrame)
        return;
    //
    //page->stopCurrentNavigation(); // this will make document page become blank, so it was commented
    //
    if (isInternalUrl(url))
    {
        QString strUrl = url.toString();
        switch (GetWizUrlType(strUrl)) {
        case WizUrl_Document:
            viewDocumentByUrl(strUrl);
            return;
        case WizUrl_Attachment:
            if (!isEditing())
            {
                viewAttachmentByUrl(view()->note().strKbGUID, strUrl);
            }
            return;
        default:
            qDebug() << QString("%1 is a wiz internal url , but we can not identify it");
            return;
        }
    }
    else
    {
        const QString scheme = url.scheme().toLower();
        if (scheme == QLatin1String("http") || scheme == QLatin1String("https"))
        {
            static const QRegularExpression wappFolderRe(
                        QStringLiteral("^/wapp/folder/([^/?#]+)/?$"),
                        QRegularExpression::CaseInsensitiveOption);
            const QRegularExpressionMatch match = wappFolderRe.match(url.path());
            if (match.hasMatch())
            {
                const QUrlQuery query(url);
                QString docGuid = query.queryItemValue(QStringLiteral("docGuid"));
                if (docGuid.isEmpty())
                    docGuid = query.queryItemValue(QStringLiteral("docguid"));
                if (!docGuid.isEmpty())
                {
                    const QString kbGuid = match.captured(1);
                    WizDatabase& targetDb = m_dbMgr.db(kbGuid);
                    WIZDOCUMENTDATA localDoc;
                    if (targetDb.documentFromGuid(docGuid, localDoc))
                    {
                        const QString wizUrl = QStringLiteral("wiz://open_document?guid=%1&kbguid=%2")
                                .arg(docGuid, kbGuid);
                        qDebug() << "Open Wiz web link internally:" << wizUrl;
                        viewDocumentByUrl(wizUrl);
                        return;
                    }
                    // Fallback: check private DB in case the link references the default personal KB
                    WIZDOCUMENTDATA privateDoc;
                    if (m_dbMgr.db().documentFromGuid(docGuid, privateDoc))
                    {
                        const QString wizUrl = QStringLiteral("wiz://open_document?guid=%1&kbguid=%2")
                                .arg(docGuid, m_dbMgr.db().kbGUID());
                        qDebug() << "Open Wiz web link in private DB:" << wizUrl;
                        viewDocumentByUrl(wizUrl);
                        return;
                    }
                }
            }
        }

        QString strUrl = url.toString();
        if (strUrl.left(12) == "http://file/")
        {
            strUrl.replace(0, 12, "file:/");
        }

        qDebug() << "Open url " << strUrl;
        QDesktopServices::openUrl(strUrl);
        return;
    }
}

bool WizDocumentWebView::isInternalUrl(const QUrl& url)
{
    return url.scheme().toLower() == "wiz";
}

bool WizStringList2Map(const QStringList& list, QMap<QString, QString>& map)
{
    for (int i = 0; i < list.size(); i++) {
        int indx = list[i].indexOf("=");
        if (indx == -1) {
            return false;
        }

        qDebug() << "key: " << list[i].left(indx).toLower();
        qDebug() << "value: " << list[i].mid(indx + 1);

        map.insert(list[i].left(indx).toLower(), list[i].mid(indx + 1));
    }

    return true;
}

void WizDocumentWebView::viewDocumentByUrl(const QString& strUrl)
{
    if (strUrl.isEmpty())
        return;

    WizMainWindow* mainWindow = qobject_cast<WizMainWindow *>(m_app.mainWindow());
    mainWindow->viewDocumentByWizKMURL(strUrl);
}

/**
 * @brief open attachment through wiz protocol on note page
 * @param strKbGUID
 * @param strUrl
 */
void WizDocumentWebView::viewAttachmentByUrl(const QString& strKbGUID, const QString& strUrl)
{
    if (strUrl.isEmpty())
        return;

    WizMainWindow* mainWindow = qobject_cast<WizMainWindow *>(m_app.mainWindow());
    mainWindow->viewAttachmentByWizKMURL(strKbGUID, strUrl);
}

void getHtmlBodyStyle(const QString& strHtml, QString& strBodyStyle)
{
    QRegExp regh("<body ([^>]*)>", Qt::CaseInsensitive);
    if (regh.indexIn(strHtml) != -1)
    {
        strBodyStyle = regh.cap(1);
    }
}

/**
 * @brief save editting note
 * @param data note data
 * @param force weather edit force
 * @param callback callback function after save, 
 */
enum class WizMarkdownConflictAction
{
    ProceedSave,
    SavedConflictCopy,
    ReloadedLatest,
    DeferredOrCancelled
};

static void wizProbeAndResolveMarkdownSaveConflictAsync(
        WizDocumentWebView* parent,
        WizDatabaseManager& dbMgr,
        const WIZDOCUMENTDATA& doc,
        const QString& html,
        bool fromAutoSave,
        std::function<void(WizMarkdownConflictAction action, const WIZDOCUMENTDATA& targetDoc, const WIZDOCUMENTDATA& copyDoc)> onDone)
{
    if (!WizIsMarkdownNote(doc) || doc.strGUID.isEmpty())
    {
        onDone(WizMarkdownConflictAction::ProceedSave, doc, WIZDOCUMENTDATA());
        return;
    }

    WizDatabase& db = dbMgr.db(doc.strKbGUID);
    WIZDOCUMENTDATA localLatest;
    const bool hasLocal = db.documentFromGuid(doc.strGUID, localLatest);
    const bool localNewer = hasLocal
            && localLatest.tDataModified.isValid()
            && doc.tDataModified.isValid()
            && localLatest.tDataModified > doc.tDataModified;

    auto finishWithCandidate = [parent, &dbMgr, doc, html, fromAutoSave, onDone](
            bool hasNewer, const WIZDOCUMENTDATA& newerDoc, bool fromRemote) {
        if (!hasNewer)
        {
            onDone(WizMarkdownConflictAction::ProceedSave, doc, WIZDOCUMENTDATA());
            return;
        }
        if (fromAutoSave)
        {
            TOLOG1("WARN: Deferring auto-save due to newer %1 version of Markdown note",
                   fromRemote ? QStringLiteral("remote") : QStringLiteral("synced"));
            onDone(WizMarkdownConflictAction::DeferredOrCancelled, doc, WIZDOCUMENTDATA());
            return;
        }
        if (!parent)
        {
            onDone(WizMarkdownConflictAction::DeferredOrCancelled, doc, WIZDOCUMENTDATA());
            return;
        }

        QMessageBox box(parent);
        box.setIcon(QMessageBox::Warning);
        box.setWindowTitle(QObject::tr("Note Conflict Detected"));
        box.setText(fromRemote
                    ? QObject::tr("A newer version of this note exists on the server. How would you like to proceed?")
                    : QObject::tr("A newer version of this note was synced while you were editing. How would you like to proceed?"));
        QPushButton* btnSaveCopy = box.addButton(QObject::tr("Save as Conflict Copy"), QMessageBox::AcceptRole);
        QPushButton* btnOverwrite = box.addButton(QObject::tr("Overwrite"), QMessageBox::DestructiveRole);
        QPushButton* btnReload = box.addButton(QObject::tr("Reload Latest"), QMessageBox::RejectRole);
        box.setDefaultButton(btnSaveCopy);
        box.exec();

        QAbstractButton* clicked = box.clickedButton();
        if (clicked == btnSaveCopy)
        {
            QString base = doc.strTitle;
            if (base.endsWith(".md", Qt::CaseInsensitive))
                base.chop(3);
            const QString ts = QDateTime::currentDateTime().toString("yyyy-MM-dd HH:mm");
            const QString copyTitle = QString("%1 (%2 %3).md")
                    .arg(base, QString::fromUtf8("\xe5\x86\xb2\xe7\xaa\x81\xe5\x89\xaf\xe6\x9c\xac"), ts);
            WIZDOCUMENTDATA copyDoc;
            const bool created = dbMgr.db(doc.strKbGUID).createDocumentAndInit(
                        html, QString(), 0, copyTitle, copyTitle, doc.strLocation, doc.strURL, copyDoc);
            onDone(created ? WizMarkdownConflictAction::SavedConflictCopy
                           : WizMarkdownConflictAction::DeferredOrCancelled,
                   doc,
                   copyDoc);
            return;
        }
        if (clicked == btnReload)
        {
            onDone(WizMarkdownConflictAction::ReloadedLatest, doc, WIZDOCUMENTDATA());
            return;
        }
        if (clicked == btnOverwrite)
        {
            onDone(WizMarkdownConflictAction::ProceedSave, newerDoc, WIZDOCUMENTDATA());
            return;
        }
        onDone(WizMarkdownConflictAction::DeferredOrCancelled, doc, WIZDOCUMENTDATA());
    };

    // During auto-save or for local-only notes, avoid network round-trips.
    if (fromAutoSave || doc.nVersion <= 0)
    {
        finishWithCandidate(localNewer, localLatest, false);
        return;
    }

    WIZUSERINFO userInfo = WizToken::userInfo();
    if (db.isGroup())
    {
        WIZGROUPDATA group;
        if (!dbMgr.db().getGroupData(doc.strKbGUID, group))
        {
            finishWithCandidate(localNewer, localLatest, false);
            return;
        }
        userInfo = WIZUSERINFO(userInfo, group);
    }

    if (userInfo.strToken.isEmpty())
    {
        finishWithCandidate(localNewer, localLatest, false);
        return;
    }

    QPointer<WizDocumentWebView> self(parent);
    const WIZDOCUMENTDATA baseDoc = doc;
    WizExecuteOnThread(WIZ_THREAD_NETWORK, [self, userInfo, baseDoc, localNewer, localLatest, finishWithCandidate]() {
        bool remoteNewer = false;
        WIZDOCUMENTDATAEX docOnServer;
        WizKMDatabaseServer server(userInfo);
        if (server.document_getInfo(baseDoc.strGUID, docOnServer)
                && docOnServer.strGUID == baseDoc.strGUID)
        {
            const bool newerVersion = (docOnServer.nVersion > baseDoc.nVersion);
            const bool newerTimestamp = (docOnServer.tDataModified.isValid()
                                         && baseDoc.tDataModified.isValid()
                                         && baseDoc.tDataModified.secsTo(docOnServer.tDataModified) > 1);
            remoteNewer = newerVersion || newerTimestamp;
        }

        WizExecuteOnThread(WIZ_THREAD_MAIN, [self, remoteNewer, docOnServer, localNewer, localLatest, finishWithCandidate]() {
            if (!self)
                return;
            if (remoteNewer)
            {
                finishWithCandidate(true, docOnServer, true);
            }
            else
            {
                finishWithCandidate(localNewer, localLatest, false);
            }
        });
    });
}

void WizDocumentWebView::saveEditingViewDocument(const WIZDOCUMENTDATA &data, bool force, std::function<void(const QVariant &)> callback)
{
    //FIXME: remove me, just for find a image losses bug.
    Q_ASSERT(!data.strGUID.isEmpty());

    // check note permission
    if (!m_dbMgr.db(data.strKbGUID).canEditDocument(data)) {
        callback(QVariant(false));
        return;
    }

    WIZDOCUMENTDATA doc = data;
    const bool fromAutoSave = m_isAutoSaving;
    QPointer<WizDocumentWebView> self(this);

    isModified([=](bool modified) {
        if (!self)
        {
            callback(QVariant(false));
            return;
        }
        if (!force)
        {
            if (!modified)
            {
                // return sucess if not force save and no change 
                callback(QVariant(true));
                return;
            }
        }
        QString strFileName = m_mapFile.value(data.strGUID);
        QString strScript = "WizEditor.getContentHtml()";

        TOLOG("saving note...");
        page()->runJavaScript(strScript, [=](const QVariant& ret){
            if (!self)
            {
                callback(QVariant(false));
                return;
            }
            if (ret.type() != QVariant::String)
            {
                TOLOG("save note failed, html is empty");
                WizMessageBox::warning(this, tr("Error"), tr("Failed to save note."));
                callback(QVariant(false));
                return;
            }

            QString html = ret.toString();
            if (html.isEmpty())
            {
                TOLOG("save note failed, html is empty");
                WizMessageBox::warning(this, tr("Error"), tr("Failed to save note."));
                callback(QVariant(false));
                return;
            }

            wizProbeAndResolveMarkdownSaveConflictAsync(
                        self, m_dbMgr, doc, html, fromAutoSave,
                        [self, html, strFileName, callback](WizMarkdownConflictAction action,
                                                            const WIZDOCUMENTDATA& targetDoc,
                                                            const WIZDOCUMENTDATA& copyDoc) {
                if (!self)
                {
                    callback(QVariant(false));
                    return;
                }
                if (action == WizMarkdownConflictAction::SavedConflictCopy)
                {
                    self->setModified(false);
                    if (self->view())
                        self->view()->viewNote(copyDoc, true);
                    callback(QVariant(true));
                    return;
                }
                if (action == WizMarkdownConflictAction::ReloadedLatest)
                {
                    self->setModified(false);
                    if (self->view())
                        self->view()->reloadNote();
                    callback(QVariant(true));
                    return;
                }
                if (action == WizMarkdownConflictAction::DeferredOrCancelled)
                {
                    callback(QVariant(false));
                    return;
                }

                self->setModified(false);
                self->m_currentNoteHtml = html;
                WizSaveUnicodeTextToUtf8File(self->m_strNoteHtmlFileName, self->m_currentNoteHtml);
                emit self->currentHtmlChanged();
                Q_EMIT self->saveDocumentRequested(targetDoc, html, strFileName, 0);
                TOLOG("save note done...");
                callback(QVariant(true));
            });
        });
    });

}

/**
 * @brief save note under read pattern
 * @param data note data
 * @param force save force
 * @param callback callback after failure or sucess 

 */
void WizDocumentWebView::saveReadingViewDocument(const WIZDOCUMENTDATA &data, bool force, std::function<void(const QVariant &)> callback)
{
    Q_UNUSED(force);
    const WIZDOCUMENTDATA doc = data;
    const bool fromAutoSave = m_isAutoSaving;
    QPointer<WizDocumentWebView> self(this);

    QString strScript = QString("WizReader.closeDocument();");
    page()->runJavaScript(strScript, [=](const QVariant& vRet) {
        if (!self)
        {
            callback(false);
            return;
        }
        // get return note content
        QString strHtml = vRet.toString();
        // has made change?
        if (!strHtml.isEmpty() && !doc.strGUID.isEmpty())
        {
            QString strFileName = m_mapFile.value(doc.strGUID);
            if (!strFileName.isEmpty())
            {
                wizProbeAndResolveMarkdownSaveConflictAsync(
                            self, m_dbMgr, doc, strHtml, fromAutoSave,
                            [self, strHtml, strFileName, callback](WizMarkdownConflictAction action,
                                                                   const WIZDOCUMENTDATA& targetDoc,
                                                                   const WIZDOCUMENTDATA& copyDoc) {
                    if (!self)
                    {
                        callback(false);
                        return;
                    }
                    if (action == WizMarkdownConflictAction::SavedConflictCopy)
                    {
                        if (self->view())
                            self->view()->viewNote(copyDoc, true);
                        callback(true);
                        return;
                    }
                    if (action == WizMarkdownConflictAction::ReloadedLatest)
                    {
                        if (self->view())
                            self->view()->reloadNote();
                        callback(true);
                        return;
                    }
                    if (action == WizMarkdownConflictAction::DeferredOrCancelled)
                    {
                        callback(false);
                        return;
                    }

                    Q_EMIT self->saveDocumentRequested(targetDoc, strHtml, strFileName, 0);
                    callback(true);
                });
                return;
            }
        }

        callback(true);
    });
}

void WizDocumentWebView::on_insertCodeHtml_requset(QString strOldHtml)
{
    QString strHtml = strOldHtml;
    if (WizGetBodyContentFromHtml(strHtml, false))
    {
        QString name("wiz_code_highlight.css");
        QString strSrcCssFileName = Utils::WizPathResolve::resourcesPath() + "files/code/" + name;
        QString strDestCssFileName = noteResourcesPath() + name;

        if (!strDestCssFileName.isEmpty() && QFile::exists(strDestCssFileName))
        {
            QFile::remove(strDestCssFileName);
        }
        if (!QFile::copy(strSrcCssFileName, strDestCssFileName))
        {
            QMessageBox::critical(this, tr("Error"), tr("Can't copy style files"));
            return;
        }
        //
        QString link = "index_files/" + name;
        //
        page()->runJavaScript(QString("WizAddCssForCode('%1');").arg(link));
        //
        editorCommandExecuteInsertHtml(strHtml, true);
    }
}


//#define DEBUG_EDITOR

/**
 * @brief Get all scripts and style files needed for rich text editor
 * 
 * @param files 
 */
void WizDocumentWebView::getAllEditorScriptAndStyleFileName(std::map<QString, QString>& files)
{
    QString strResourcePath = Utils::WizPathResolve::resourcesPath();
    QString strHtmlEditorPath = strResourcePath + "files/wizeditor/";
    QString strWebEnginePath = strResourcePath + "files/webengine/";
    QString strSplitJS = QUrl::fromLocalFile(strHtmlEditorPath + "wizSplitView.js").toString();
    QString strJsYamlJS = QUrl::fromLocalFile(strHtmlEditorPath + "dependency/js-yaml/js-yaml.min.js").toString();
    QString strGfmMicromarkJS = QUrl::fromLocalFile(strHtmlEditorPath + "dependency/gfm/micromark-gfm.min.js").toString();
    QString strGfmRenderJS = QUrl::fromLocalFile(strHtmlEditorPath + "wizGfmRender.js").toString();
    QString strStandardMdCodecJS = QUrl::fromLocalFile(strHtmlEditorPath + "wizStandardMdCodec.js").toString();
    //
#ifdef DEBUG_EDITOR
    QString strEditorJS = "http://192.168.1.73:8080/libs/wizEditor/wizEditorForMac.js";
    QString strInit = QUrl::fromLocalFile(strHtmlEditorPath + "editorHelper.js").toString();
#else
    QString strEditorJS = QUrl::fromLocalFile(strHtmlEditorPath + "wizEditorForMac.js").toString();
    QString strWebChannelJS = QUrl::fromLocalFile(strWebEnginePath + "wizwebchannel.js").toString();
    QString strInit = QUrl::fromLocalFile(strHtmlEditorPath + "editorHelper.js").toString();
#endif
    //
    files.clear();
    files[strEditorJS] = "";
    files[strWebChannelJS] = "";
    files[strInit] = "";
    files[strSplitJS] = "";
    files[strJsYamlJS] = "";
    files[strGfmMicromarkJS] = "";
    files[strGfmRenderJS] = "";
    files[strStandardMdCodecJS] = "";
    //
    /*
     *
     * load note gradually, not need now
    QString tempCss = QUrl::fromLocalFile(strHtmlEditorPath + "tempeditorstyle.css").toString();
    QString tempCssLoadOnly = QUrl::fromLocalFile(strHtmlEditorPath + "tempeditorstyle_loadonly.css").toString();
    //
    files[tempCss] = "wiz_unsave_style";
    files[tempCssLoadOnly] = "wiz_style_for_load";
    */

}



void WizDocumentWebView::insertScriptAndStyleCore(QString& strHtml, const std::map<QString, QString>& files)
{
    Q_ASSERT(!files.empty());
    for (std::map<QString, QString>::const_iterator it = files.begin(); it != files.end(); it++)
    {
        QString url = it->first;
        QString strFileName = QUrl(url).toLocalFile();
        QString name = it->second;
        //
#ifndef DEBUG_EDITOR
        if (!strFileName.isEmpty())
        {
            Q_ASSERT(WizPathFileExists(strFileName));
        }
#endif
        //
        QString strExt = Utils::WizMisc::extractFileExt(strFileName);
        if (strExt.isEmpty())
        {
            strExt = Utils::WizMisc::extractFileExt(url);
        }
        //
        if (0 == strExt.compare(".css", Qt::CaseInsensitive))
        {
            if (name.isEmpty()) {
                name = "wiz_inner_style";
            }
            //
            QString strTag = WizFormatString2(
                        "<link rel=\"stylesheet\" type=\"text/css\" href=\"%1\" name=\"%2\" wiz_style=\"unsave\" charset=\"utf-8\">",
                        url, name);
            //
            if (strHtml.indexOf(strTag) == -1)
            {
                WizHTMLAppendTextInHead(strTag, strHtml);
            }
        }
        else if (0 == strExt.compare(".js", Qt::CaseInsensitive))
        {
            if (name.isEmpty()) {
                name = "wiz_inner_script";
            }
            QString	strTag = WizFormatString2(
                    "<script type=\"text/javascript\" src=\"%1\" name=\"%2\" wiz_style=\"unsave\" charset=\"utf-8\"></script>",
                    url, name);
            //
            if (strHtml.indexOf(strTag) == -1)
            {
                WizHTMLAppendTextInHead(strTag, strHtml);
            }
        }
        else
        {
            Q_ASSERT(false);
        }
    }
    //
    QString strTemplateJsFileName = ::Utils::WizPathResolve::wizTemplateJsFilePath();
    if (QFileInfo(strTemplateJsFileName).exists())
    {
        strTemplateJsFileName = QUrl::fromLocalFile(strTemplateJsFileName).toString();
        QString strTag = QString(
            "<script type=\"text/javascript\" src=\"%1\" wiz_style=\"unsave\" charset=\"utf-8\"></script>")
            .arg(strTemplateJsFileName);
        
        WizHTMLAppendTextInHead(strTag, strHtml);
    }
}


void WizDocumentWebView::addDefaultScriptsToDocumentHtml(QString htmlFileName)
{
    QString strHtml;
    bool ret = WizLoadUnicodeTextFromFile(htmlFileName, strHtml);
    if (!ret) {
        // hide client and show error
        return;
    }

    m_currentNoteHtml = strHtml;
    emit currentHtmlChanged();

    std::map<QString, QString> files;
    getAllEditorScriptAndStyleFileName(files);
    insertScriptAndStyleCore(strHtml, files);

    replaceDefaultCss(strHtml);

    ::WizSaveUnicodeTextToUtf8File(htmlFileName, strHtml, true);

}


/**
 * @brief read text and insert style table and insert rich editter script from note file, then load changed html to page
 * @param editorMode
 */
void WizDocumentWebView::loadDocumentInWeb(WizEditorMode editorMode)
{
    QString strGUID = view()->note().strGUID;
    QString strFileName = m_mapFile.value(strGUID);
    if (strFileName.isEmpty()) {
        return;
    }
    //
    QString strHtml;
    bool ret = WizLoadUnicodeTextFromFile(strFileName, strHtml);
    if (!ret) {
        // hide client and show error
        return;
    }

    addDefaultScriptsToDocumentHtml(strFileName);

    WizEditorMode oldMode = m_currentEditorMode;
    m_currentEditorMode = editorMode;
    if (oldMode != m_currentEditorMode)
    {
        if (m_currentEditorMode != modeReader) {
            Q_EMIT focusIn();
        } else {
            Q_EMIT focusOut();
        }

    }
    // Always sync the title bar: a new note's view mode can be chosen by
    // WizDocumentView::initStat before the first load request arrives.
    view()->titleBar()->setEditorMode(m_currentEditorMode);

    if (m_currentEditorMode != modeReader) {
        m_timerAutoSave.start();
    } else {
        m_timerAutoSave.stop();
    }

    m_strNoteHtmlFileName = strFileName;
    load(QUrl::fromLocalFile(strFileName));

    onNoteLoadFinished();
}

void WizDocumentWebView::onNoteLoadFinished()
{
    WizGlobal::instance()->emitViewNoteLoaded(view(), view()->note(), true);
}

/*!
    Set the \a mode of editor and try to save document before switching mode.
    Editor will try to save document.
*/
void WizDocumentWebView::setEditorMode(WizEditorMode mode)
{
    if (mode == modeSplit && !WizIsMarkdownNote(view()->note()))
        mode = modeEditor;

    if (m_currentEditorMode == mode)
        return;

    bool editing = mode != modeReader;

    // show editor toolbar properly
    if (!editing && hasFocus()) {
        Q_EMIT focusOut();
    }

    if (editing && hasFocus()) {
        Q_EMIT focusIn();
    }

    WIZDOCUMENTDATA docData;
    WizDatabase& db = m_dbMgr.db(view()->note().strKbGUID);
    if (!db.documentFromGuid(view()->note().strGUID, docData))
        return;

    const quint64 generation = ++m_editorGeneration;
    QPointer<WizDocumentWebView> self(this);
    const QString noteGuid = view()->note().strGUID;
    trySaveDocument(docData, false, [=](const QVariant&){
        if (!self || generation != self->m_editorGeneration)
            return;
        if (!self->view() || self->view()->note().strGUID != noteGuid)
            return;
        self->enableEditor(mode);
        if (mode != modeReader) {
            self->setFocus(Qt::MouseFocusReason);
            self->editorFocus();
        }
    });

    m_currentEditorMode = mode;

    if (editing) {
        m_timerAutoSave.start();
    } else {
        m_timerAutoSave.stop();
    }
}

/**
 * @brief save note
 * @param data note data
 * @param force save force
 * @param callback callback if fail
 */
void WizDocumentWebView::trySaveDocument(const WIZDOCUMENTDATA& data, bool force, std::function<void(const QVariant &)> callback)
{
    if (!view()->noteLoaded())  //encrypting note & has been loaded
    {
        // callback after fail
        callback(QVariant(false));
        return;
    }

    if (isEditing())
    {
        // save note under editable pattern
        saveEditingViewDocument(data, force, callback);
    }
    else
    {
        // save note under read pattern
        saveReadingViewDocument(data, force, callback);
    }
}

void WizDocumentWebView::editorCommandQueryCommandValue(const QString& strCommand, std::function<void(const QString& value)> callback)
{
    QString script = "document.queryCommandValue('" + strCommand +"');";
    page()->runJavaScript(script, [=](const QVariant& ret){
        //
        callback(ret.toString());
        //
    });
}

void WizDocumentWebView::editorCommandQueryCommandState(const QString& strCommand, std::function<void(int state)> callback)
{
    QString script = "document.queryCommandState('" + strCommand +"');";
    page()->runJavaScript(script, [=](const QVariant& ret){
        //
        callback(ret.toInt());
        //
    });
}

/*
 * Execute command and also save status to undostack.
 * All commands execute from client which may modify document MUST invoke this
 * instead of use frame's evaluateJavascript.
 */
void WizDocumentWebView::editorCommandExecuteCommand(const QString& strCommand,
                                                      const QString& arg1 /* = QString() */,
                                                      const QString& arg2 /* = QString() */,
                                                      const QString& arg3 /* = QString() */)
{
    QString strExec = QString("WizEditor.execCommand('%1'").arg(strCommand);
    if (!arg1.isEmpty()) {
        strExec += ", " + arg1;
    }

    if (!arg2.isEmpty()) {
        strExec += ", " + arg2;
    }

    if (!arg3.isEmpty()) {
        strExec += ", " + arg3;
    }

    strExec += ");";

    qDebug() << strExec;

    page()->runJavaScript(strExec);
    //
    setModified(true);
}


bool WizDocumentWebView::editorCommandQueryMobileFileReceiverState()
{
    return m_app.userSettings().receiveMobileFile();
}

void WizDocumentWebView::editorCommandExecuteParagraph(const QString& strType)
{
    WizGetAnalyzer().logAction("editorParagraph");
    editorCommandExecuteCommand("formatBlock", "false", "'" + strType + "'");
}

void WizDocumentWebView::editorCommandExecuteInsertHtml(const QString& strHtml, bool bNotSerialize)
{
    QString s = bNotSerialize ? "true" : "false";
    //
    QString base64Html = WizStringToBase64(strHtml);
    base64Html.replace("\r", "");
    base64Html.replace("\n", "");
    QString code = QString("WizEditor.insertB64Html('%1')").arg(base64Html);
    //
    page()->runJavaScript(code);
    //editorCommandExecuteCommand("insertHtml", s, "'" + strHtml + "'");
}


void WizDocumentWebView::editorCommandExecutePastePlainText()
{
    QClipboard* clip = QApplication::clipboard();
    if (!clip)
        return;
    const QMimeData* data = clip->mimeData();
    if (!data)
        return;
    QString text = data->text();

    QString base64Text = WizStringToBase64(text);
    QString js = QString("WizEditor.pasteB64('', '%1')").arg(base64Text);
    page()->runJavaScript(js);
}

void WizDocumentWebView::editorCommandExecuteIndent()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("indent");
    editorCommandExecuteCommand("indent");
}

void WizDocumentWebView::editorCommandExecuteOutdent()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("outdent");
    editorCommandExecuteCommand("outdent");
}

void WizDocumentWebView::editorCommandExecuteLinkInsert()
{
    if (!m_editorInsertLinkForm) {
        m_editorInsertLinkForm = new WizEditorInsertLinkForm(window());
        connect(m_editorInsertLinkForm, SIGNAL(accepted()), SLOT(on_editorCommandExecuteLinkInsert_accepted()));
    }
    //
    page()->runJavaScript("WizEditor.link.getCurrentLink();", [=](const QVariant& vLink){
        //
        QString strUrl = vLink.toString();
        if (strUrl.isEmpty()) {
            strUrl = "http://";
        }
        //
        m_editorInsertLinkForm->setUrl(strUrl);

        m_editorInsertLinkForm->exec();

        WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
        analyzer.logAction("linkInsert");
        //
    });
}

void WizDocumentWebView::on_editorCommandExecuteLinkInsert_accepted()
{
    // append http if not exist
    QString strUrl = m_editorInsertLinkForm->getUrl();
    if (strUrl.isEmpty() || strUrl == "http://") {
        //
        QString code = "WizEditor.link.removeSelectedLink();";
        page()->runJavaScript(code);
        //
    } else {
        QUrl url(strUrl);
        if (url.scheme().isEmpty())
        {
            strUrl = "http://" + strUrl;
        }
        else
        {
            strUrl = url.toString();
        }
        //
        QString code = QString("WizEditor.link.setCurrentLink('%1');").arg(strUrl);
        //
        page()->runJavaScript(code);
    }
}

void WizDocumentWebView::editorCommandExecuteLinkRemove()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("unlink");
    editorCommandExecuteCommand("unlink");
}

void WizDocumentWebView::editorCommandExecuteFindReplace()
{
    if (!m_searchReplaceWidget)
    {
        m_searchReplaceWidget = new WizSearchReplaceWidget(this);
        //
        connect(m_searchReplaceWidget, SIGNAL(findPre(QString,bool)), SLOT(findPre(QString,bool)));
        connect(m_searchReplaceWidget, SIGNAL(findNext(QString,bool)), SLOT(findNext(QString,bool)));
        connect(m_searchReplaceWidget, SIGNAL(replaceCurrent(QString,QString)), SLOT(replaceCurrent(QString,QString)));
        connect(m_searchReplaceWidget, SIGNAL(replaceAndFindNext(QString,QString,bool)), SLOT(replaceAndFindNext(QString,QString,bool)));
        connect(m_searchReplaceWidget, SIGNAL(replaceAll(QString,QString,bool)), SLOT(replaceAll(QString,QString,bool)));
    }

    QRect rect = geometry();
    QPoint leftTop = pos();
    if (parentWidget())
        leftTop = parentWidget()->mapToGlobal(leftTop);
    rect.moveTo(leftTop);
    m_searchReplaceWidget->showInEditor(rect);
    m_searchReplaceWidget->setSourceText(selectedText());

    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("findReplace");

}

void WizDocumentWebView::innerFindText(QString text, bool next, bool matchCase)
{
    bool back = !next;
    QString code = QString("find('%1', %2, %3, true)").arg(text)
            .arg(back ? "true" : "false")
            .arg(matchCase ? "true" : "false");
    page()->runJavaScript(code);

}

static QString strOldSearchText = "";
static bool strOldCase = false;
void WizDocumentWebView::findPre(QString strTxt, bool bCasesensitive)
{
    //FIXME:  there is a problem here, HighlightAllOccurrences can not be used togethor with find one.
    if (strOldSearchText != strTxt || strOldCase != bCasesensitive)
    {
        // clear highlight
        //findText("");
        strOldSearchText = strTxt;
        strOldCase = bCasesensitive;
    }
    QWebEnginePage::FindFlags options;
    options |= QWebEnginePage::FindBackward;
    if (bCasesensitive)
    {
        options |= QWebEnginePage::FindCaseSensitively;
    }
    //
    findText(strTxt, options);
    //innerFindText(strTxt, false, bCasesensitive);
}

void WizDocumentWebView::findNext(QString strTxt, bool bCasesensitive)
{
    if (strOldSearchText != strTxt || strOldCase != bCasesensitive)
    {
        //findText("", 0);
        strOldSearchText = strTxt;
        strOldCase = bCasesensitive;
    }
    QWebEnginePage::FindFlags options;
    if (bCasesensitive)
    {
        options |= QWebEnginePage::FindCaseSensitively;
    }
    //
    findText(strTxt, options);
    //innerFindText(strTxt, true, bCasesensitive);
}

void WizDocumentWebView::replaceCurrent(QString strSource, QString strTarget)
{
    QString strExec = QString("WizEditor.replace('%1', '%2', true)").arg(strSource).arg(strTarget);
    page()->runJavaScript(strExec);
}

void WizDocumentWebView::replaceAndFindNext(QString strSource, QString strTarget, bool bCasesensitive)
{
    QString strExec = QString("WizEditor.replace('%1', '%2', %3)").arg(strSource).arg(strTarget).arg(bCasesensitive ? "true" : "false");
    page()->runJavaScript(strExec);
}

void WizDocumentWebView::replaceAll(QString strSource, QString strTarget, bool bCasesensitive)
{
    QString strExec = QString("WizEditor.replaceAll('%1', '%2', %3)").arg(strSource).arg(strTarget).arg(bCasesensitive ? "true" : "false");
    page()->runJavaScript(strExec);
    setModified(true);
}

void WizDocumentWebView::editorCommandExecuteFontFamily(const QString& strFamily)
{
    WizGetAnalyzer().logAction(QString("editorSetFontFamily : %1").arg(strFamily));
    editorCommandExecuteCommand("fontName", "false", "'" + strFamily + "'");
}

void WizDocumentWebView::editorCommandExecuteFontSize(const QString& strSize)
{
    WizGetAnalyzer().logAction(QString("editorSetFontSize : %1pt").arg(strSize));
    //
    CString strStyle = WizFormatString1("{\\\"font-size\\\" : \\\"%1pt\\\"}", strSize);
    CString strScript = WizFormatString1("WizEditor.modifySelectionDom(JSON.parse(\"%1\"))", strStyle);

    page()->runJavaScript(strScript);
    setModified(true);
}

void WizDocumentWebView::editorCommandExecuteBackColor(const QColor& color)
{
    if (color == QColor(Qt::transparent)) {
       //editorCommandExecuteCommand("backColor", "false", "'default'");
    }
    else {
        editorCommandExecuteCommand("backColor", "false", "'" + color.name() + "'");
    }
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("backColor");
}

void WizDocumentWebView::editorCommandExecuteForeColor(const QColor& color)
{
    if (color == QColor(Qt::transparent)) {
        //editorCommandExecuteCommand("foreColor", "false", "'default'");
    }
    else {
        editorCommandExecuteCommand("foreColor", "false", "'" + color.name() + "'");
    }
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("foreColor");
}

void WizDocumentWebView::editorCommandExecuteBold()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("bold");
    editorCommandExecuteCommand("bold");
}

void WizDocumentWebView::editorCommandExecuteItalic()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("italic");
    editorCommandExecuteCommand("italic");
}

void WizDocumentWebView::editorCommandExecuteUnderLine()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("underline");
    editorCommandExecuteCommand("underline");
}

void WizDocumentWebView::editorCommandExecuteStrikeThrough()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("strikethrough");
    editorCommandExecuteCommand("strikethrough");
}

void WizDocumentWebView::editorCommandExecuteSubScript()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("subscript");
    editorCommandExecuteCommand("subscript");
}

void WizDocumentWebView::editorCommandExecuteSuperScript()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("superscript");
    editorCommandExecuteCommand("superscript");
}

void WizDocumentWebView::editorCommandExecuteJustifyLeft()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("justifyLeft");
    editorCommandExecuteCommand("JustifyLeft");
}

void WizDocumentWebView::editorCommandExecuteJustifyRight()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("justifyRight");
    editorCommandExecuteCommand("JustifyRight");
}

void WizDocumentWebView::editorCommandExecuteJustifyCenter()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("justifyCenter");
    editorCommandExecuteCommand("JustifyCenter");
}

void WizDocumentWebView::editorCommandExecuteJustifyJustify()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("justifyJustify");
    editorCommandExecuteCommand("justify", "'justify'");
}

void WizDocumentWebView::editorCommandExecuteInsertOrderedList()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertOrderedList");
    editorCommandExecuteCommand("insertOrderedList");
}

void WizDocumentWebView::editorCommandExecuteInsertUnorderedList()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertUnorderedList");
    editorCommandExecuteCommand("insertUnorderedList");
}

void WizDocumentWebView::editorCommandExecuteTableInsert(int row, int col)
{
    QString code = QString("WizEditor.table.insertTable(%1, %2);").arg(col).arg(row);
    //
    page()->runJavaScript(code);
}


void WizDocumentWebView::on_editorCommandExecuteScreenShot_imageAccepted(QPixmap pix)
{
    QObject *ssSender = qobject_cast<QObject*>(sender());
    if (ssSender)
        delete ssSender;

    setWindowVisibleOnScreenShot(true);

    if (pix.isNull())
        return;

    CString strFileName = noteResourcesPath() + WizIntToStr(WizGetTickCount()) + ".png";
    if (!pix.save(strFileName)) {
        TOLOG("ERROR: Can't save clipboard image to file");
        return;
    }

    insertImage(strFileName);
}

void WizDocumentWebView::on_editorCommandExecuteScreenShot_finished()
{
    QObject *ssSender = qobject_cast<QObject*>(sender());
    if (ssSender)
        delete ssSender;

    setWindowVisibleOnScreenShot(true);
}

void WizDocumentWebView::editorCommandExecuteInsertHorizontal()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertHorizontal");
    editorCommandExecuteCommand("InsertHorizontalRule");
}

void WizDocumentWebView::editorCommandExecuteInsertCheckList()
{
    QString strExec = "WizEditor.todo.setTodo();";
    page()->runJavaScript(strExec);

    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertCheckList");
}

void WizDocumentWebView::editorCommandExecuteInsertImage()
{
    static QString initPath = QDir::homePath();
    QStringList strImgFileList = QFileDialog::getOpenFileNames(0, tr("Image File"), initPath, tr("Images (*.png *.bmp *.gif *.jpg)"));
    if (strImgFileList.isEmpty())
        return;
    //
    QString strImagePath = noteResourcesPath();

    CWizStdStringArray files;
    foreach (QString strImgFile, strImgFileList)
    {
        QString destImageFileName = strImagePath + ::WizGenGUIDLowerCaseLetterOnly()
                + Utils::WizMisc::extractFileExt(strImgFile);
        //
        if (QFile::copy(strImgFile, destImageFileName))
        {
            files.push_back(QUrl::fromLocalFile(destImageFileName).toString());
        }
        //
        initPath = Utils::WizMisc::extractFilePath(strImgFile);
    }
    //
    CString param;
    WizStringArrayToText(files, param, "*");
    //WizEditor.img.insertByPath('./img01.jpg');
    QString script = QString("WizEditor.img.insertByPath('%1');").arg(param);
    page()->runJavaScript(script);

    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertImage");
}


void WizDocumentWebView::editorCommandExecuteStartMarkup()
{
    QString js = QString("WizEditor.marker.start();");
    page()->runJavaScript(js);
}


void WizDocumentWebView::editorCommandExecuteStopMarkup()
{
    QString js = QString("WizEditor.marker.quit();");
    page()->runJavaScript(js);
}


void WizDocumentWebView::editorExecJs(QString js)
{
    page()->runJavaScript(js);
}

void WizDocumentWebView::onViewMindMap(bool on)
{
    if (on) {
        QString title = view()->note().strTitle;
        QString js = QString("WizEditor.outline.showMinder(`%1`);").arg(title.replace("`", "\\`"));
        editorExecJs(js);
    } else {
        QString js = "WizEditor.outline.hideMinder();";
        editorExecJs(js);
    }
}

void WizDocumentWebView::editorCommandExecuteInsertPainter()
{
    view()->changeType("svgpainter");
    QString js = QString("WizEditor.createSvg()");
    page()->runJavaScript(js);
}


void WizDocumentWebView::editorCommandExecuteInsertDate()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertDate");
    //
    QString date = QDate::currentDate().toString(Qt::DefaultLocaleLongDate);
    editorCommandExecuteInsertHtml(date, false);
}

void WizDocumentWebView::editorCommandExecuteInsertTime()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertTime");
    //
    QString time = QTime::currentTime().toString(Qt::DefaultLocaleLongDate);
    editorCommandExecuteInsertHtml(time, false);
}

void WizDocumentWebView::editorCommandExecuteRemoveFormat()
{
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("removeFormat");
    editorCommandExecuteCommand("removeFormat");
}

void WizDocumentWebView::editorCommandExecuteFormatPainterOn(bool multi)
{
    QString script = QString("WizEditor.formatPainter.on(%1);").arg(multi ? "true" : "false");
    //
    page()->runJavaScript(script, [=] (const QVariant& vRet) {
        if (vRet.type() == QVariant::Bool) {
            if (!vRet.toBool()) {
                //
                TOLOG("Can't stsart format painter");

            }
        }

    });
    //
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("formatPainter");
}

void WizDocumentWebView::editorCommandExecuteFormatPainterOff()
{
    QString script = QString("WizEditor.formatPainter.off();");
    //
    page()->runJavaScript(script, [=] (const QVariant& vRet) {
        if (vRet.type() == QVariant::Bool) {
            if (!vRet.toBool()) {
                //
                TOLOG("Can't stsart format painter");

            }
        }

    });
    //
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("formatPainter");
}

void WizDocumentWebView::editorCommandExecuteInsertCode()
{
    page()->runJavaScript("WizEditor.code.insertCode();");
    //
    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("insertCode");
}

void WizDocumentWebView::editorCommandExecuteMobileImage(bool bReceiveImage)
{
    WizMainWindow* mainWindow = qobject_cast<WizMainWindow *>(m_app.mainWindow());
    if (bReceiveImage && m_app.userSettings().needShowMobileFileReceiverUserGuide())
    {
        mainWindow->showMobileFileReceiverUserGuide();
    }

    m_app.userSettings().setReceiveMobileFile(bReceiveImage);
    mainWindow->setMobileFileReceiverEnable(bReceiveImage);

    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("mobileImage");
}

void WizDocumentWebView::editorCommandExecuteScreenShot()
{
    WizScreenShotHelper* helper = new WizScreenShotHelper();

    connect(helper, SIGNAL(screenShotCaptured(QPixmap)),
            SLOT(on_editorCommandExecuteScreenShot_imageAccepted(QPixmap)));
    connect(helper, SIGNAL(shotScreenQuit()), SLOT(on_editorCommandExecuteScreenShot_finished()));

    setWindowVisibleOnScreenShot(false);
    QTimer::singleShot(200, helper, SLOT(startScreenShot()));

    WizAnalyzer& analyzer = WizAnalyzer::getAnalyzer();
    analyzer.logAction("screenShot");
}


void WizDocumentWebView::saveAsPDF()
{
    CString strTitle = view()->note().strTitle;
    WizMakeValidFileNameNoPath(strTitle);
    static QString strInitPath = QDir::homePath();
    QString strInitFileName = Utils::WizMisc::addBackslash2(strInitPath) + Utils::WizMisc::extractFileTitle(strTitle);
    //
    QString strFileName = QFileDialog::getSaveFileName(this, QString(),
                                                       strInitFileName,
                                                       tr("PDF Files (*.pdf)"));
    //
    if (strFileName.isEmpty())
        return;
    //
    strInitPath = Utils::WizMisc::extractFilePath(strFileName);
    //
    if (::WizPathFileExists(strFileName))
    {
        ::WizDeleteFile(strFileName);
    }
    //
    QPrinter::Unit marginUnit =  (QPrinter::Unit)m_app.userSettings().printMarginUnit();
    double marginTop = m_app.userSettings().printMarginValue(wizPositionTop);
    double marginBottom = m_app.userSettings().printMarginValue(wizPositionBottom);
    double marginLeft = m_app.userSettings().printMarginValue(wizPositionLeft);
    double marginRight = m_app.userSettings().printMarginValue(wizPositionRight);
    QMarginsF margins(marginLeft, marginTop, marginRight, marginBottom);
    //
    const QPageLayout layout = QPageLayout(QPageSize(QPageSize::A4), QPageLayout::Portrait, margins);
    //
    page()->printToPdf(strFileName, layout);
}

namespace {

void reportExportFailure(QWidget* parent, const QString& strMessage)
{
    TOLOG(strMessage);
    if (parent)
        WizMessageBox::warning(parent, QObject::tr("Error"), strMessage);
}

struct ExportFailureReporter
{
    QPointer<WizDocumentWebView> web;
    std::shared_ptr<bool> reported = std::make_shared<bool>(false);

    void report(const QString& strMessage)
    {
        if (*reported)
            return;
        *reported = true;
        reportExportFailure(web.data(), strMessage);
    }
};

bool isExportNoteActive(const QPointer<WizDocumentWebView>& web, const QString& strGUID)
{
    if (!web)
        return false;
    WizDocumentView* documentView = web->view();
    return documentView && documentView->note().strGUID == strGUID;
}

// Export into a temporary sibling directory of the destination. The
// destination is only modified after the whole export has been produced.
bool prepareExportStage(const QString& strFinalFileName, QString& strStageDir, QString& strStageFileName)
{
    const QFileInfo info(strFinalFileName);
    if (info.fileName().isEmpty() || info.absolutePath().isEmpty())
        return false;
    strStageDir = info.absolutePath() + "/.wiz-export-" + ::WizGenGUIDLowerCaseLetterOnly() + "/";
    if (!QDir().mkpath(strStageDir))
    {
        strStageDir.clear();
        strStageFileName.clear();
        return false;
    }
    strStageFileName = strStageDir + info.fileName();
    return true;
}

QString stageBackupDir(const QString& strStageDir)
{
    QString strRoot = strStageDir;
    if (strRoot.endsWith('/'))
        strRoot.chop(1);
    return strRoot + ".bak/";
}

bool restoreBackupFolder(const QString& strBackupDir, const QString& strFinalFolder)
{
    return QDir().rename(strBackupDir + "resources", strFinalFolder);
}

// Move the staged resource folder and HTML/Markdown file to their final
// locations. Existing files are kept in a backup until the whole commit has
// succeeded, so a failed commit does not destroy the previous export.
bool commitExportStage(const QString& strStageDir, const QString& strStageFileName,
                       const QString& strFinalFileName, const QString& strResFolder,
                       QString* pErrorMessage)
{
    const QFileInfo finalInfo(strFinalFileName);
    const QString strFinalDir = finalInfo.absolutePath() + "/";
    const QString strBackupDir = stageBackupDir(strStageDir);
    if (!QDir().mkpath(strBackupDir))
    {
        if (pErrorMessage)
            *pErrorMessage = QString("export: can't create backup folder %1").arg(strBackupDir);
        return false;
    }
    bool bMovedOldResources = false;
    bool bMovedNewResources = false;
    bool bMovedOldFile = false;
    auto cleanBackup = [&]() { QDir(strBackupDir).removeRecursively(); };
    auto rollback = [&]() {
        if (bMovedOldFile)
            QFile::rename(strBackupDir + "file", strFinalFileName);
        if (bMovedNewResources)
            QDir(strFinalDir + strResFolder).removeRecursively();
        if (bMovedOldResources)
            restoreBackupFolder(strBackupDir, strFinalDir + strResFolder);
        cleanBackup();
    };
    if (!strResFolder.isEmpty())
    {
        const QString strStageFolder = strStageDir + strResFolder;
        if (QDir(strStageFolder).exists())
        {
            const QString strFinalFolder = strFinalDir + strResFolder;
            if (QDir(strFinalFolder).exists())
            {
                if (!QDir().rename(strFinalFolder, strBackupDir + "resources"))
                {
                    cleanBackup();
                    if (pErrorMessage)
                        *pErrorMessage = QString("export: can't backup resource folder %1").arg(strFinalFolder);
                    return false;
                }
                bMovedOldResources = true;
            }
            if (!QDir().rename(strStageFolder, strFinalFolder))
            {
                rollback();
                if (pErrorMessage)
                    *pErrorMessage = QString("export: can't move resource folder to %1").arg(strFinalFolder);
                return false;
            }
            bMovedNewResources = true;
        }
    }
    if (QFile::exists(strFinalFileName))
    {
        if (!QFile::rename(strFinalFileName, strBackupDir + "file"))
        {
            rollback();
            if (pErrorMessage)
                *pErrorMessage = QString("export: can't backup existing file %1").arg(strFinalFileName);
            return false;
        }
        bMovedOldFile = true;
    }
    if (!QFile::rename(strStageFileName, strFinalFileName))
    {
        rollback();
        if (pErrorMessage)
            *pErrorMessage = QString("export: can't move exported file to %1").arg(strFinalFileName);
        return false;
    }
    cleanBackup();
    return true;
}

bool replaceFileWithStaged(const QString& strStageFileName, const QString& strFinalFileName)
{
    const bool bExists = QFile::exists(strFinalFileName);
    const QString strBackupFileName = strFinalFileName + ".wiz-export-old-" + ::WizGenGUIDLowerCaseLetterOnly();
    if (bExists && !QFile::rename(strFinalFileName, strBackupFileName))
        return false;
    if (!QFile::rename(strStageFileName, strFinalFileName))
    {
        if (bExists)
            QFile::rename(strBackupFileName, strFinalFileName);
        return false;
    }
    if (bExists)
        QFile::remove(strBackupFileName);
    return true;
}

// WizDatabase::exportToHtmlFile(names the resource folder with the
// HTML-escaped file title, while the exported HTML references it as the raw
// title (HTML attributes are decoded by the browser). Rename the folder so
// that the on-disk name matches the references used by the exported HTML and
// Markdown. Return the folder name that actually exists on disk.
QString normalizeExportedResourceFolder(const QString& strExportedHtmlFileName)
{
    const QString strExportedPath = Utils::WizMisc::extractFilePath(strExportedHtmlFileName);
    const QString strFileTitle = Utils::WizMisc::extractFileTitle(strExportedHtmlFileName);
    const QString strRawFolder = strFileTitle + "_files";
    const QString strEscapedFolder = strFileTitle.toHtmlEscaped() + "_files";
    if (strRawFolder == strEscapedFolder)
        return strRawFolder;
    QDir dir(strExportedPath);
    const bool bRawExists = dir.exists(strRawFolder);
    const bool bEscapedExists = dir.exists(strEscapedFolder);
    if (!bEscapedExists)
        return strRawFolder;
    if (bRawExists)
    {
        if (!QDir(dir.filePath(strRawFolder)).removeRecursively())
        {
            TOLOG(QString("export: failed to remove stale resource folder %1").arg(strRawFolder));
            return strEscapedFolder;
        }
    }
    if (!dir.rename(strEscapedFolder, strRawFolder))
    {
        TOLOG(QString("export: failed to rename resource folder %1 to %2")
              .arg(strEscapedFolder, strRawFolder));
        return dir.exists(strEscapedFolder) ? strEscapedFolder : strRawFolder;
    }
    return strRawFolder;
}

QString markdownResourceFolderUrl(const QString& strFolder)
{
    static const char hexDigits[] = "0123456789ABCDEF";
    const QByteArray utf8 = strFolder.toUtf8();
    QString strEncoded;
    for (int i = 0; i < utf8.size(); ++i)
    {
        const unsigned char ch = static_cast<unsigned char>(utf8.at(i));
        // Keep '&' literal when it is part of the folder name (e.g. A&B_files):
        // Markdown stores the destination literally, so HTML-escaping it would
        // point at a non-existent folder. It is still encoded when it could be
        // read as an HTML character reference.
        if (ch == '&')
        {
            bool bEntityLike = false;
            const int nLen = utf8.size();
            if (i + 1 < nLen)
            {
                if (utf8.at(i + 1) == '#')
                    bEntityLike = true;
                else
                {
                    int j = i + 1;
                    while (j < nLen && (std::isalnum(static_cast<unsigned char>(utf8.at(j))) || utf8.at(j) == '_'))
                        ++j;
                    if (j > i + 1 && j < nLen && utf8.at(j) == ';')
                        bEntityLike = true;
                }
            }
            if (!bEntityLike)
            {
                strEncoded += QChar('&');
                continue;
            }
        }
        const bool bUnreserved =
                (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') ||
                (ch >= '0' && ch <= '9') || ch == '-' || ch == '.' ||
                ch == '_' || ch == '~' || ch == '/';
        if (bUnreserved)
            strEncoded += QChar(ch);
        else
        {
            strEncoded += QChar('%');
            strEncoded += QChar(hexDigits[ch >> 4]);
            strEncoded += QChar(hexDigits[ch & 0x0F]);
        }
    }
    return strEncoded;
}

void replaceLiteralForward(QString& strText, const QString& strNeedle, const QString& strReplacement)
{
    if (strNeedle.isEmpty())
        return;
    int nPos = 0;
    while ((nPos = strText.indexOf(strNeedle, nPos)) != -1)
    {
        strText.replace(nPos, strNeedle.length(), strReplacement);
        nPos += strReplacement.length();
    }
}

QString rewriteExportedHtmlFolderRef(const QString& strHtml, const QString& strFileTitle,
                                     const QString& strActualResFolder)
{
    const QString strExportedRef = strFileTitle.toHtmlEscaped() + "_files/";
    const QString strActualRef = strActualResFolder.toHtmlEscaped() + "/";
    if (strExportedRef == strActualRef)
        return strHtml;
    QString strRet = strHtml;
    replaceLiteralForward(strRet, strExportedRef, strActualRef);
    return strRet;
}

QString rewriteReaderHtmlIndexFiles(const QString& strHtml, const QString& strActualResFolder)
{
    QString strRet = strHtml;
    replaceLiteralForward(strRet, QStringLiteral("index_files/"),
                           strActualResFolder.toHtmlEscaped() + "/");
    return strRet;
}

QString markdownSourceWithResources(const QString& strSource, const QString& strResFolder)
{
    QString strRet = strSource;
    replaceLiteralForward(strRet, QStringLiteral("index_files/"),
                           markdownResourceFolderUrl(strResFolder) + "/");
    return strRet;
}

// Read index.html from the copy stored in the database, so the export uses
// the saved note content instead of the current web view state.
QString readSavedNoteHtml(WizDatabase* db, const WIZDOCUMENTDATA& doc)
{
    if (!db)
        return QString();
    const QString strTempFolder = Utils::WizPathResolve::tempPath()
            + "md-export-" + ::WizGenGUIDLowerCaseLetterOnly() + "/";
    ::WizEnsurePathExists(strTempFolder);
    QString strHtml;
    if (db->extractZiwFileToFolder(doc, strTempFolder))
    {
        ::WizLoadUnicodeTextFromFile(strTempFolder + "index.html", strHtml);
    }
    QDir(strTempFolder).removeRecursively();
    return strHtml;
}

bool waitForDocumentSaved(const QPointer<WizDocumentView>& documentView, const QString& strGUID, int nTimeoutMs)
{
    if (!documentView)
        return false;
    QEventLoop loop;
    QTimer timer;
    timer.setSingleShot(true);
    bool bSaved = false;
    QObject::connect(&timer, &QTimer::timeout, &loop, &QEventLoop::quit);
    QMetaObject::Connection conn = QObject::connect(documentView.data(), &WizDocumentView::documentSaved,
        &loop, [&](const QString& strDocumentGuid, WizDocumentView* pView) {
            if (pView == documentView.data() && strDocumentGuid == strGUID)
            {
                bSaved = true;
                loop.quit();
            }
        });
    QObject::connect(documentView.data(), &QObject::destroyed, &loop, [&]() { loop.quit(); });
    timer.start(nTimeoutMs);
    loop.exec();
    if (documentView)
        QObject::disconnect(conn);
    return bSaved;
}

// In editing mode the save request is handled asynchronously by the document
// saver thread. Flush the note to the database first and continue the export
// only after the save completes, so resources pasted right before exporting
// are included. Export still proceeds if the save fails or times out.
void flushNoteBeforeExport(const QPointer<WizDocumentWebView>& webPtr,
                           const QPointer<WizDatabase>& dbPtr,
                           const WIZDOCUMENTDATA& doc,
                           std::function<void(const WIZDOCUMENTDATA&)> callback)
{
    if (!webPtr || !dbPtr || !webPtr->isEditing())
    {
        callback(doc);
        return;
    }
    QPointer<WizDocumentView> documentView = webPtr->view();
    if (!documentView)
    {
        callback(doc);
        return;
    }
    const QString strGUID = doc.strGUID;
    std::shared_ptr<bool> saveRequested = std::make_shared<bool>(false);
    QMetaObject::Connection conn = QObject::connect(webPtr.data(), &WizDocumentWebView::saveDocumentRequested,
        webPtr.data(), [saveRequested](const WIZDOCUMENTDATA&, const QString&, const QString&, int, bool) {
            *saveRequested = true;
        });
    webPtr->trySaveDocument(doc, false, [=](const QVariant& vRet) {
        if (webPtr)
            QObject::disconnect(conn);
        if (!vRet.toBool() && webPtr)
            TOLOG(QString("export: saving note before export failed, guid=%1").arg(strGUID));
        if (*saveRequested && documentView)
        {
            if (!waitForDocumentSaved(documentView, strGUID, 15000))
                TOLOG(QString("export: timeout waiting for note saved, guid=%1").arg(strGUID));
        }
        WIZDOCUMENTDATA savedDoc = doc;
        if (dbPtr)
            dbPtr->documentFromGuid(strGUID, savedDoc);
        callback(savedDoc);
    });
}

QString markdownSourceForExport(const QVariant& vModified,
                                const QPointer<WizDocumentWebView>& web,
                                const QPointer<WizDatabase>& db,
                                const WIZDOCUMENTDATA& doc)
{
    QString source;
    if (isExportNoteActive(web, doc.strGUID))
        source = vModified.toString();
    if (source.trimmed().isEmpty() && db)
    {
        const QString strHtml = readSavedNoteHtml(db.data(), doc);
        if (!strHtml.isEmpty())
            source = WizFileExporter::htmlToMarkdown(strHtml);
    }
    return source;
}

} // namespace

void WizDocumentWebView::saveAsMarkdown()
{
    // prepare file and dir
    CString strTitle = view()->note().strTitle;
    WizMakeValidFileNameNoPath(strTitle);
    static QString strInitPath = QDir::homePath();
    QString strInitFileName = Utils::WizMisc::addBackslash2(strInitPath) + strTitle;
    // destination file address
    QString strIndexFileName = QFileDialog::getSaveFileName(this, QString(),
                                                       strInitFileName,
                                                       tr("Markdown Files (*.md)"));
    if (strIndexFileName.isEmpty())
        return;
    strInitPath = Utils::WizMisc::extractFilePath(strIndexFileName);
    saveAsMarkdown(strIndexFileName);
}

void WizDocumentWebView::saveAsMarkdown(QString& strIndexFileName, bool bSaveResource)
{
    Q_UNUSED(bSaveResource);
    if (strIndexFileName.isEmpty())
        return;
    WizDocumentView* documentView = view();
    if (!documentView)
        return;
    QPointer<WizDocumentWebView> self(this);
    QPointer<WizDatabase> dbPtr(&m_dbMgr.db(documentView->note().strKbGUID));
    WIZDOCUMENTDATA docData;
    if (!dbPtr || !dbPtr->documentFromGuid(documentView->note().strGUID, docData))
        docData = documentView->note();
    const QString strFinalFileName = strIndexFileName;
    auto reporter = std::make_shared<ExportFailureReporter>();
    reporter->web = self;
    auto doExport = [=](const WIZDOCUMENTDATA& savedDoc) {
        const WIZDOCUMENTDATA doc = savedDoc;
        if (!dbPtr)
        {
            reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't export html file."));
            return;
        }
        QString strStageDir;
        QString strStageFileName;
        if (!prepareExportStage(strFinalFileName, strStageDir, strStageFileName))
        {
            reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't write file."));
            return;
        }
        auto cleanupStage = [=]() { QDir(strStageDir).removeRecursively(); };
        if (!dbPtr->exportToHtmlFile(doc, strStageFileName))
        {
            cleanupStage();
            reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't export html file."));
            return;
        }
        const QString strResFolder = normalizeExportedResourceFolder(strStageFileName);
        auto finishWithSource = [=](QString source) {
            if (source.trimmed().isEmpty())
            {
                cleanupStage();
                reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: note content is empty."));
                return;
            }
            source = markdownSourceWithResources(source, strResFolder);
            if (!::WizSaveUnicodeTextToUtf8File(strStageFileName, source, false))
            {
                cleanupStage();
                reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't write file."));
                return;
            }
            QString strError;
            if (!commitExportStage(strStageDir, strStageFileName, strFinalFileName, strResFolder, &strError))
            {
                if (!strError.isEmpty())
                    TOLOG(strError);
                cleanupStage();
                reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't write file."));
                return;
            }
            cleanupStage();
        };
        if (self && self->isEditing() && isExportNoteActive(self, doc.strGUID))
        {
            QPointer<QWebEnginePage> pagePtr(self->page());
            if (!pagePtr)
            {
                finishWithSource(markdownSourceForExport(QVariant(), self, dbPtr, doc));
                return;
            }
            // cannot be standard markdown for inner contanined table, todo, picture
            pagePtr->runJavaScript(QString("WizEditor.getMarkdownSrc({escapeHtml: false});"),
                                   [=](const QVariant& vModified) {
                finishWithSource(markdownSourceForExport(vModified, self, dbPtr, doc));
            });
            return;
        }
        finishWithSource(markdownSourceForExport(QVariant(), self, dbPtr, doc));
    };
    flushNoteBeforeExport(self, dbPtr, docData, doExport);
}

void WizDocumentWebView::saveAsPlainMarkdown(QString& destFileName, std::function<void(QString fileName)> callback)
{
    if (destFileName.isEmpty())
        return;
    WizDocumentView* documentView = view();
    if (!documentView)
        return;
    QPointer<WizDocumentWebView> self(this);
    QPointer<WizDatabase> dbPtr(&m_dbMgr.db(documentView->note().strKbGUID));
    WIZDOCUMENTDATA docData;
    if (!dbPtr || !dbPtr->documentFromGuid(documentView->note().strGUID, docData))
        docData = documentView->note();
    const QString strFinalFileName = destFileName;
    auto reporter = std::make_shared<ExportFailureReporter>();
    reporter->web = self;
    auto doExport = [=](const WIZDOCUMENTDATA& savedDoc) {
        const WIZDOCUMENTDATA doc = savedDoc;
        auto finishWithSource = [=](QString source) {
            if (source.trimmed().isEmpty())
            {
                reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: note content is empty."));
                return;
            }
            const QString strTempFileName = strFinalFileName + ".wiz-export-" + ::WizGenGUIDLowerCaseLetterOnly();
            if (!::WizSaveUnicodeTextToUtf8File(strTempFileName, source, false))
            {
                QFile::remove(strTempFileName);
                reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't write file."));
                return;
            }
            if (!replaceFileWithStaged(strTempFileName, strFinalFileName))
            {
                QFile::remove(strTempFileName);
                reporter->report(WizDocumentWebView::tr("Failed to export note as Markdown: can't write file."));
                return;
            }
            if (callback)
                callback(strFinalFileName);
        };
        if (self && self->isEditing() && isExportNoteActive(self, doc.strGUID))
        {
            QPointer<QWebEnginePage> pagePtr(self->page());
            if (!pagePtr)
            {
                finishWithSource(markdownSourceForExport(QVariant(), self, dbPtr, doc));
                return;
            }
            pagePtr->runJavaScript(QString("WizEditor.getMarkdownSrc({escapeHtml: false});"),
                                   [=](const QVariant& vModified) {
                finishWithSource(markdownSourceForExport(vModified, self, dbPtr, doc));
            });
            return;
        }
        finishWithSource(markdownSourceForExport(QVariant(), self, dbPtr, doc));
    };
    flushNoteBeforeExport(self, dbPtr, docData, doExport);
}

void WizDocumentWebView::saveAsPlainText(QString& destFileName, std::function<void(QString fileName)> callback)
{
    // prepare note data
    WIZDOCUMENTDATA docData;
    WizDatabase& db = m_dbMgr.db(view()->note().strKbGUID);
    if (!db.documentFromGuid(view()->note().strGUID, docData))
        return;
    trySaveDocument(docData, false, [=](const QVariant&){
        //FIXME: cannot asure note temp file is newest
        // make sure current donot have file
        if (destFileName.isEmpty())
            return;
        //
        if (::WizPathFileExists(destFileName))
        {
            ::WizDeleteFile(destFileName);
        }
        // read html
        QString strHtml;
        QString strFileName = m_mapFile.value(docData.strGUID);
        bool ret = WizLoadUnicodeTextFromFile(strFileName, strHtml);
        if (!ret)
        {
            return;
        }
        // get pure text
        QTextDocument doc;
        doc.setHtml(strHtml);
        QString strText = doc.toPlainText(); //auto deHtmlEscaped
        strText.replace("&nbsp", " "); // older version exsits unnomarlly &ngsp, so cannot be jump by QTextDocument
        // write file 
        if(WizSaveUnicodeTextToUtf8File(destFileName, strText, false))
        {
            callback(destFileName);
        }
    });
}

/**
 * @brief save note be html, include resource file
 */
void WizDocumentWebView::saveAsHtml()
{
    WizDocumentView* documentView = view();
    if (!documentView)
        return;
    CString strTitle = view()->note().strTitle;
    WizMakeValidFileNameNoPath(strTitle);
    strTitle = Utils::WizMisc::extractFileTitle(strTitle);
    //
    static QString strInitPath = QDir::homePath();
    QString strInitFileName = Utils::WizMisc::addBackslash2(strInitPath) + Utils::WizMisc::extractFileTitle(strTitle);
    //
    QString strIndexFileName = QFileDialog::getSaveFileName(this, QString(),
                                                       strInitFileName,
                                                       tr("Html Files (*.html)"));
    //
    if (strIndexFileName.isEmpty())
        return;
    //
    strInitPath = Utils::WizMisc::extractFilePath(strIndexFileName);
    //
    QPointer<WizDocumentWebView> self(this);
    QPointer<WizDatabase> dbPtr(&m_dbMgr.db(documentView->note().strKbGUID));
    WIZDOCUMENTDATA docData;
    if (!dbPtr || !dbPtr->documentFromGuid(documentView->note().strGUID, docData))
        docData = documentView->note();
    const QString strFinalFileName = strIndexFileName;
    auto reporter = std::make_shared<ExportFailureReporter>();
    reporter->web = self;
    auto doExport = [=](const WIZDOCUMENTDATA& savedDoc) {
        const WIZDOCUMENTDATA doc = savedDoc;
        if (!dbPtr)
        {
            reporter->report(WizDocumentWebView::tr("Failed to export note as HTML."));
            return;
        }
        QString strStageDir;
        QString strStageFileName;
        if (!prepareExportStage(strFinalFileName, strStageDir, strStageFileName))
        {
            reporter->report(WizDocumentWebView::tr("Failed to export note as HTML."));
            return;
        }
        auto cleanupStage = [=]() { QDir(strStageDir).removeRecursively(); };
        if (!dbPtr->exportToHtmlFile(doc, strStageFileName))
        {
            cleanupStage();
            reporter->report(WizDocumentWebView::tr("Failed to export note as HTML."));
            return;
        }
        const QString strResFolder = normalizeExportedResourceFolder(strStageFileName);
        const QString strFileTitle = Utils::WizMisc::extractFileTitle(strStageFileName);
        QString strBaseHtml;
        if (::WizLoadUnicodeTextFromFile(strStageFileName, strBaseHtml))
        {
            strBaseHtml = rewriteExportedHtmlFolderRef(strBaseHtml, strFileTitle, strResFolder);
            ::WizSaveUnicodeTextToUtf8File(strStageFileName, strBaseHtml, true);
        }
        auto finishWithHtml = [=](QString strHtml) {
            if (!strHtml.trimmed().isEmpty())
            {
                if (!::WizSaveUnicodeTextToUtf8File(strStageFileName, strHtml, true))
                {
                    cleanupStage();
                    reporter->report(WizDocumentWebView::tr("Failed to export note as HTML."));
                    return;
                }
            }
            QString strError;
            if (!commitExportStage(strStageDir, strStageFileName, strFinalFileName, strResFolder, &strError))
            {
                if (!strError.isEmpty())
                    TOLOG(strError);
                cleanupStage();
                reporter->report(WizDocumentWebView::tr("Failed to export note as HTML."));
                return;
            }
            cleanupStage();
        };
        auto finishWithSavedHtml = [=]() {
            QString strHtml = readSavedNoteHtml(dbPtr.data(), doc);
            if (!strHtml.trimmed().isEmpty())
                finishWithHtml(rewriteReaderHtmlIndexFiles(strHtml, strResFolder));
            else
                finishWithHtml(QString());
        };
        if (WizIsMarkdownNote(doc) && self && !self->isEditing() && isExportNoteActive(self, doc.strGUID))
        {
            QPointer<QWebEnginePage> pagePtr(self->page());
            if (pagePtr)
            {
                pagePtr->runJavaScript(QString("WizReader.getRenderDocument();"), [=](const QVariant& vRet) {
                    QString strHtml = vRet.toString();
                    if (!isExportNoteActive(self, doc.strGUID))
                        strHtml.clear();
                    if (!strHtml.trimmed().isEmpty())
                        finishWithHtml(rewriteReaderHtmlIndexFiles(strHtml, strResFolder));
                    else
                        finishWithSavedHtml();
                });
                return;
            }
        }
        finishWithSavedHtml();
    };
    flushNoteBeforeExport(self, dbPtr, docData, doExport);
}

/**
 * @brief save note be rendered html, exclude resource file
 * @param destFileName
 * @param callback
 */
void WizDocumentWebView::saveAsRenderedHtml(QString& destFileName, std::function<void(QString fileName)> callback)
{
    //FIXME: should trimmed Wiz's Script and Style.
    //Script: name="wiz_inner_script", wiz_style="unsave", src="contains: odemirror"
    //Style: id="wiz_custom_css", id="wiz_tmp_style_reader_common", name="wiz_tmp_editor_style"
    //          id="wiz_tmp_style_reader_block_scroll", id="wiz_tmp_style_code_common", name="wiz_tmp_editor_style"
    //          id="wiz_tmp_style_code_reader"
    //Tags: wiz_tmp_tag
    // not need remove those staff, for need rendered html page
    page()->toHtml([=](const QString& strHtml){
        //
        if(::WizSaveUnicodeTextToUtf8File(destFileName, strHtml, false))
            callback(destFileName);
    });
}

/**
 * @brief is note content modified
 * @param callback callback to judge wether saved succefully
 */
void WizDocumentWebView::isModified(std::function<void(bool modified)> callback)
{
    if (m_bContentsChanged)
    {
        callback(true);
        return;
    }
    // judge modify through native js edit function
    page()->runJavaScript(QString("WizEditor.isModified();"), [=](const QVariant& vModified){
        //
        callback(vModified.toBool());

    });
}

/**
 * @brief set note content changed
 * @param b changed?
 */
void WizDocumentWebView::setModified(bool b)
{
    m_bContentsChanged = b;
    page()->runJavaScript("WizEditor.setUnModified()");
}

void WizDocumentWebView::undo()
{
    page()->runJavaScript("WizEditor.undo()");
}

void WizDocumentWebView::redo()
{
    page()->runJavaScript("WizEditor.redo()");
}

QString WizDocumentWebView::getUserGuid()
{
    return m_dbMgr.db().getUserGuid();
}


QString WizDocumentWebView::getUserAvatarFilePath()
{
    int size = 24;
    QString strFileName;
    QString strUserID = m_dbMgr.db().getUserId();
    if (WizAvatarHost::customSizeAvatar(strUserID, size, size, strFileName))
        return strFileName;


    return QString();
}

QString WizDocumentWebView::getUserAlias()
{
    QString strKbGUID = view()->note().strKbGUID;
    return m_dbMgr.db(strKbGUID).getUserAlias();
}


bool WizDocumentWebView::isPersonalDocument()
{
    QString strKbGUID = view()->note().strKbGUID;
    QString dbKbGUID = m_dbMgr.db().kbGUID();
    return strKbGUID.isEmpty() || (strKbGUID == dbKbGUID);
}

QString WizDocumentWebView::getCurrentNoteHtml()
{
    return m_currentNoteHtml;
}


void copyFileToFolder(const QString& strFileFolder, const QString& strIndexFile, \
                         const QStringList& strResourceList)
{
    //copy index file
    QString strFolderIndex = strFileFolder + "index.html";
    if (strIndexFile != strFolderIndex)
    {
        QFile::remove(strFolderIndex);
        QFile::copy(strIndexFile, strFolderIndex);
    }

    //copy resources to temp folder
    QString strResourcePath = strFileFolder + "index_files/";
    for (int i = 0; i < strResourceList.count(); i++)
    {
        if (QFile::exists(strResourceList.at(i)))
        {
            QFile::copy(strResourceList.at(i), strResourcePath + Utils::WizMisc::extractFileName(strResourceList.at(i)));
        }
    }
}

bool WizDocumentWebView::hasEditPermissionOnCurrentNote()
{
    WIZDOCUMENTDATA docData = view()->note();
    WizDatabase& db = m_dbMgr.db(docData.strKbGUID);
    return db.canEditDocument(docData) && !WizDatabase::isInDeletedItems(docData.strLocation);
}

void WizDocumentWebView::changeCurrentDocumentType(const QString &strType)
{
    WIZDOCUMENTDATA docData = view()->note();
    WizDatabase& db = m_dbMgr.db(docData.strKbGUID);
    docData.strType = strType;
    db.modifyDocumentInfoEx(docData);
}

bool WizDocumentWebView::checkListClickable()
{
    WizDocumentView* v = view();
    if (!m_dbMgr.db(v->note().strKbGUID).isGroup())
    {
        emit clickingTodoCallBack(false, false);
        return true;
    }

    if (v->checkListClickable())
    {
        emit clickingTodoCallBack(false, false);
        v->setStatusToEditingByCheckList();
        return true;
    }
    emit clickingTodoCallBack(true, true);
    return false;
}

bool WizDocumentWebView::shouldAddCustomCSS()
{
    const WIZDOCUMENTDATA& data = view()->note();
    // note from web page canot add self define style 
    bool styledNote = data.strURL.startsWith("http");
    if (styledNote)
        return false;

    bool isMarkdown = WizIsMarkdownNote(data) && !view()->isEditing();

    return !isMarkdown;
}

bool WizDocumentWebView::canRenderMarkdown()
{
    const WIZDOCUMENTDATA& doc = view()->note();

    if (view()->isEditing())
        return false;

    return WizIsMarkdownNote(doc);
}

bool WizDocumentWebView::canEditNote()
{
    return view()->isEditing();
}

// used in editor initialize
QString WizDocumentWebView::getLocalLanguage()
{
    QLocale locale;
    if (locale.language() == QLocale::Chinese)
    {
        if (locale.country() == QLocale::China)
            return "zh-cn";
        else if (locale.country() == QLocale::Taiwan)
            return "zh-tw";
    }

    return "en";
}

void WizDocumentWebView::onSelectionChange(const QString& currentStyle)
{
    Q_EMIT statusChanged(currentStyle);
}


void WizDocumentWebView::onClickedSvg(const QString& data)
{
    const WIZDOCUMENTDATA note = view()->note();
    //
    trySaveDocument(note, true, [=] (const QVariant) {
        //
        ::WizExecuteOnThread(WIZ_THREAD_MAIN, [=] {
            //
            editHandwritingNote(m_dbMgr, note, m_strNoteHtmlFileName, data, WizMainWindow::instance());
            addDefaultScriptsToDocumentHtml(m_strNoteHtmlFileName);
            load(QUrl::fromLocalFile(m_strNoteHtmlFileName));
        });
    });

}

void WizDocumentWebView::updateSvg(QString data)
{
    //
    data = data.replace("\\", "\\\\");
    QString js = QString("WizEditor.replaceSvg(`%1`)").arg(data);
    page()->runJavaScript(js);
    //
}


void WizDocumentWebView::saveCurrentNote()
{
    WizExecuteOnThread(WIZ_THREAD_MAIN, [=]{
        //
        onTimerAutoSaveTimout();
        //
    });
}

void WizDocumentWebView::onReturn()
{
    WizExecuteOnThread(WIZ_THREAD_MAIN, [=]{
        //
        tryResetTitle();
        //
    });
}


void WizDocumentWebView::doCopy()
{
    page()->triggerAction(QWebEnginePage::Copy, false);
}


void WizDocumentWebView::doPaste()
{
    WizExecuteOnThread(WIZ_THREAD_MAIN, [=]{
        //
        onPasteCommand();
        //
    });
}


void WizDocumentWebView::afterCopied()
{
    WizWebEnginePage::processCopiedData();
}

void WizDocumentWebView::onMarkerUndoStatusChanged(QString data)
{
    emit markerUndoStatusChanged(data);

}
void WizDocumentWebView::onMarkerInitiated(QString data)
{
    emit markerInitiated(data);
}

static std::map<QString, QWebEnginePage::WebAction> g_webActions;
void initWebActions(QWebEnginePage* page)
{
    if (!g_webActions.empty())
        return;
    //
    for (int action = QWebEnginePage::NoWebAction + 1;
         action < QWebEnginePage::WebActionCount;
         action++)
    {
        QWebEnginePage::WebAction a = (QWebEnginePage::WebAction)action;
        QAction* actionObj = page->action(a);
        //
        QString text = actionObj->text();
        g_webActions[text] = a;
        //
        text = text.replace("&", "");
        g_webActions[text] = a;
    }
}

QWebEnginePage::WebAction menuText2WebAction(QWebEnginePage* page, QString text)
{
    initWebActions(page);

    text = text.replace("&", "");
    auto it = g_webActions.find(text);
    if (it == g_webActions.end())
        return QWebEnginePage::NoWebAction;

    return it->second;
}

#define WIZEDITOR_ACTION_GOOGLE         QObject::tr("Use \"Google\" search")
#define WIZEDITOR_ACTION_BAIDU           QObject::tr("Use \"Baidu\" search")
#define WIZEDITOR_ACTION_CUT            QObject::tr("Cut")
#define WIZEDITOR_ACTION_COPY           QObject::tr("Copy")
#define WIZEDITOR_ACTION_PASTE          QObject::tr("Paste")
#define WIZEDITOR_ACTION_PASTE_PLAIN    QObject::tr("Paste plain text")
#define WIZEDITOR_ACTION_REMOVE_LINK    QObject::tr("Remove link")

void WizDocumentWebView::showContextMenu(const QPoint &pos)
{
    QWebEnginePage* page = this->page();
    if (!page)
        return;

    QMenu *menu = createStandardContextMenu();
    if (!menu)
        return;

    bool editing = isEditing();

    bool hasPasteMenu = false;
    bool hasLinkMenu = false;

    // get all actions of menu
    // FIXME: 不要使用这种遍历方法，速度有点慢，参考Qt浏览器实现示例
    QList<QAction*> actions = menu->actions();
    for (QAction* action : actions)
    {
        QWebEnginePage::WebAction a = menuText2WebAction(page, action->iconText());
        switch (a)
        {
        case QWebEnginePage::Copy:
            action->setText(QObject::tr("Copy"));
            break;
        case QWebEnginePage::Unselect:
            action->setText(QObject::tr("Unselect"));
            break;
        case QWebEnginePage::Back:
        case QWebEnginePage::Forward:
        case QWebEnginePage::Stop:
        case QWebEnginePage::Reload:
#if QT_VERSION >= 0x050600
        case QWebEnginePage::DownloadImageToDisk:
#endif
#if QT_VERSION >= 0x050800
        case QWebEnginePage::ViewSource:
#endif
            menu->removeAction(action);
            break;

        case QWebEnginePage::Paste:
            hasPasteMenu = true;
            break;
        case QWebEnginePage::OpenLinkInThisWindow:
        case QWebEnginePage::OpenLinkInNewWindow:
        case QWebEnginePage::OpenLinkInNewTab:
        case QWebEnginePage::DownloadLinkToDisk:
            menu->removeAction(action);
            hasLinkMenu = true;
            break;
        case QWebEnginePage::CopyLinkToClipboard:
            hasLinkMenu = true;
            break;
        default:
            break;
        }
    }

    if (!selectedText().isEmpty())
    {
        if (!menu->actions().isEmpty())
        {
            menu->addSeparator();
        }
        menu->addAction(WIZEDITOR_ACTION_GOOGLE, this, SLOT(on_editor_google_triggered()));
        menu->addAction(WIZEDITOR_ACTION_BAIDU, this, SLOT(on_editor_baidu_triggered()));
    }
    //
    if (editing)
    {
        if (!hasPasteMenu)
        {
            if (!menu->actions().isEmpty())
            {
                menu->addSeparator();
            }

            menu->addAction(WIZEDITOR_ACTION_PASTE, this, SLOT(on_editor_paste_triggered()));
            menu->addAction(WIZEDITOR_ACTION_PASTE_PLAIN, this, SLOT(on_editor_pastePlain_triggered()));
        }

        if (hasLinkMenu)
        {
            menu->addAction(WIZEDITOR_ACTION_REMOVE_LINK, this, SLOT(on_editor_removeLink_triggered()));
        }
    }

    if (menu->actions().isEmpty())
        return;

    menu->popup(pos);

    WizGetAnalyzer().logAction("editorContextMenu");
}
