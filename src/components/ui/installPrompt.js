// Independent from authentication and task data. The browser owns installation.
export function initInstallPrompt(win = window, doc = document) {
    const panel = doc.getElementById('taskify-install');
    const installButton = doc.getElementById('taskify-install-button');
    const helpButton = doc.getElementById('taskify-install-help-button');
    const helpPanel = doc.getElementById('taskify-install-help');
    const helpText = doc.getElementById('taskify-install-help-text');
    const status = doc.getElementById('taskify-install-status');

    if (!panel || !installButton || !helpButton || !helpPanel || !helpText || !status) return;

    const displayMode = win.matchMedia('(display-mode: standalone)');
    const onAndroid = win.navigator.userAgentData?.platform === 'Android' ||
        /Android/i.test(win.navigator.userAgent);
    const isStandalone = () => displayMode.matches || win.navigator.standalone === true;
    let offeredPrompt = null;
    let prompting = false;
    let installedInThisPage = false;

    helpText.textContent = onAndroid
        ? 'In Chrome on Android, open the browser menu (⋮) and choose Install app or Add to Home screen, if available. Follow the browser’s confirmation. If neither option appears, you can continue using Taskify in your browser.'
        : 'Open your browser’s menu and look for an option to install the app or add it to your home screen, if available. Follow the browser’s confirmation. You can continue using Taskify in your browser.';

    function setHelp(expanded) {
        helpPanel.hidden = !expanded;
        helpButton.setAttribute('aria-expanded', String(expanded));
    }

    function render() {
        const unavailable = installedInThisPage || isStandalone();
        if (unavailable) offeredPrompt = null;
        panel.hidden = unavailable || (!onAndroid && !offeredPrompt && !prompting && !status.textContent);
        installButton.hidden = unavailable || (!offeredPrompt && !prompting);
        installButton.disabled = prompting;
    }

    function onInstallOffer(event) {
        if (installedInThisPage || isStandalone() || typeof event.prompt !== 'function') return;
        // Save the actual browser-supplied event for a deliberate button press.
        event.preventDefault();
        offeredPrompt = event;
        if (!prompting) status.textContent = '';
        render();
    }

    async function onInstallClick() {
        if (!offeredPrompt || prompting || installedInThisPage || isStandalone()) return;
        const offer = offeredPrompt;
        const hadFocusAtActivation = doc.activeElement === installButton;
        // An offer is single use; another attempt needs a new browser event.
        offeredPrompt = null;
        prompting = true;
        status.textContent = '';
        setHelp(false);
        render();

        try {
            const result = await offer.prompt();
            const choice = result?.outcome ? result : await offer.userChoice;
            if (installedInThisPage || isStandalone()) return;
            if (choice?.outcome === 'accepted') {
                // Acceptance of the native dialogue is not proof that installation finished.
                status.textContent = 'Install request accepted. Check your home screen after the browser finishes.';
            } else if (choice?.outcome === 'dismissed') {
                status.textContent = 'Installation cancelled. You can try again if the browser offers another prompt.';
                setHelp(true);
            } else {
                status.textContent = 'The browser did not confirm the install request. Use the installation instructions if available.';
                setHelp(true);
            }
        } catch {
            if (!installedInThisPage && !isStandalone()) {
                status.textContent = 'The install prompt was unavailable. You can use the browser menu if it offers installation.';
                setHelp(true);
            }
        } finally {
            prompting = false;
            const hadFocus = doc.activeElement === installButton ||
                (hadFocusAtActivation && doc.activeElement === doc.body);
            render();
            // Keep keyboard users oriented when the consumed prompt button disappears.
            if (hadFocus && installButton.hidden && !panel.hidden) helpButton.focus();
        }
    }

    win.addEventListener('beforeinstallprompt', onInstallOffer);
    win.addEventListener('appinstalled', () => {
        installedInThisPage = true;
        offeredPrompt = null;
        status.textContent = '';
        setHelp(false);
        render();
    });
    const onDisplayChange = () => {
        if (isStandalone()) {
            status.textContent = '';
            setHelp(false);
        }
        render();
    };
    if (typeof displayMode.addEventListener === 'function') {
        displayMode.addEventListener('change', onDisplayChange);
    } else if (typeof displayMode.addListener === 'function') {
        displayMode.addListener(onDisplayChange);
    }
    installButton.addEventListener('click', onInstallClick);
    helpButton.addEventListener('click', () => setHelp(helpPanel.hidden));
    render();
}

if (typeof window !== 'undefined' && typeof document !== 'undefined') {
    initInstallPrompt();
}
