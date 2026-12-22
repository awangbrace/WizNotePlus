#include "widgets/WizAccountTransferDialog.h"

#include <QComboBox>
#include <QDialogButtonBox>
#include <QFormLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QRadioButton>
#include <QVBoxLayout>

#include "core/WizAccountTransfer.h"

WizAccountTransferDialog::WizAccountTransferDialog(const QString& sourceSummary,
                                                   const QString& excludeAccountFolder,
                                                   QWidget* parent)
    : QDialog(parent)
{
    setWindowTitle(tr("Copy / Move to Another Account"));
    setMinimumWidth(420);

    QVBoxLayout* mainLayout = new QVBoxLayout(this);

    QLabel* labelSource = new QLabel(tr("Source: %1").arg(sourceSummary), this);
    labelSource->setWordWrap(true);
    mainLayout->addWidget(labelSource);

    QFormLayout* form = new QFormLayout();
    m_comboAccount = new QComboBox(this);
    const QVector<WizLocalAccountInfo> accounts = WizAccountTransfer::listLocalAccounts(excludeAccountFolder);
    for (const WizLocalAccountInfo& acc : accounts)
    {
        m_comboAccount->addItem(acc.displayName(), acc.folderName);
    }
    form->addRow(tr("Target account:"), m_comboAccount);

    m_comboFolder = new QComboBox(this);
    m_comboFolder->setEditable(true);
    form->addRow(tr("Target folder:"), m_comboFolder);

    QHBoxLayout* modeLayout = new QHBoxLayout();
    m_radioCopy = new QRadioButton(tr("Copy"), this);
    m_radioMove = new QRadioButton(tr("Move (delete source)"), this);
    m_radioCopy->setChecked(true);
    modeLayout->addWidget(m_radioCopy);
    modeLayout->addWidget(m_radioMove);
    modeLayout->addStretch();
    form->addRow(tr("Action:"), modeLayout);

    mainLayout->addLayout(form);

    if (accounts.isEmpty())
    {
        QLabel* hint = new QLabel(
                    tr("No other local accounts found. Log in to another account at least once first."),
                    this);
        hint->setWordWrap(true);
        mainLayout->addWidget(hint);
    }

    QDialogButtonBox* buttons = new QDialogButtonBox(QDialogButtonBox::Ok | QDialogButtonBox::Cancel, this);
    buttons->button(QDialogButtonBox::Ok)->setEnabled(!accounts.isEmpty());
    connect(buttons, &QDialogButtonBox::accepted, this, &QDialog::accept);
    connect(buttons, &QDialogButtonBox::rejected, this, &QDialog::reject);
    mainLayout->addWidget(buttons);

    connect(m_comboAccount, QOverload<int>::of(&QComboBox::currentIndexChanged),
            this, &WizAccountTransferDialog::onTargetAccountChanged);

    if (!accounts.isEmpty())
        onTargetAccountChanged(0);
}

void WizAccountTransferDialog::onTargetAccountChanged(int index)
{
    m_comboFolder->clear();
    if (index < 0)
        return;

    const QString folderName = m_comboAccount->itemData(index).toString();
    QStringList locations;
    if (WizAccountTransfer::listAccountFolders(folderName, locations))
    {
        m_comboFolder->addItems(locations);
    }
    if (m_comboFolder->count() == 0)
        m_comboFolder->addItem(QStringLiteral("/My Notes/"));
}

QString WizAccountTransferDialog::targetAccountFolder() const
{
    return m_comboAccount->currentData().toString();
}

QString WizAccountTransferDialog::targetLocation() const
{
    return m_comboFolder->currentText().trimmed();
}

bool WizAccountTransferDialog::isMoveMode() const
{
    return m_radioMove->isChecked();
}

bool WizAccountTransferDialog::hasAvailableAccounts() const
{
    return m_comboAccount->count() > 0;
}
