// The university's own sign-in page in a web view (SECURITY_REQUIREMENTS S7, SCHOOL_SYNC_MAIS §2, SCHOOL_SYNC_AIS). Tabula never sees
// the password: no script of ours runs in the page, nothing reads the form, no autofill of ours. The store is non-persistent and
// is emptied when the view goes; only the pages the system's policy allows open (`MAISSignInPolicy`, `AISSignInPolicy`). After a
// page that may be signed in has loaded, the cookies go to `onCookies`, which proves the session with the core's own read; then the caller
// removes this view, and with it the web view and its store.
// Certificate errors: no authentication-challenge handler, so WebKit's default (cancel) applies. Inspection stays off.
// APIs (developer.apple.com, checked 2027-01-01): WKWebsiteDataStore.nonPersistent(), .allWebsiteDataTypes(),
//   removeData(ofTypes:modifiedSince:completionHandler:), WKHTTPCookieStore.getAllCookies(_:), WKWebView.isInspectable (iOS 16.4,
//   default false), WKNavigationDelegate webView(_:decidePolicyFor:) async, webView(_:didFinish:).
import SwiftUI
import TimetableCore
import TimetableUI
import WebKit

struct SchoolSignInWebView: UIViewRepresentable {
    /// The sign-in page, already allowed by the policy.
    let start: URL?
    let decide: @MainActor (_ url: URL?, _ isMainFrame: Bool, _ isLinkTap: Bool) -> MAISSignInPolicy.Navigation
    let mayBeSignedIn: @MainActor (URL?) -> Bool
    /// The address of the page shown (for the visible address line).
    let onAddress: @MainActor (URL?) -> Void
    /// A page on another host was not opened: a tapped link (`linkElsewhere`) or the sign-in itself (`signInElsewhere`).
    let onRefused: @MainActor (MAISSignInPolicy.Navigation) -> Void
    let onCookies: @MainActor ([MAISSignInPolicy.Cookie]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.dataDetectorTypes = []
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.isInspectable = false
        view.allowsLinkPreview = false
        view.navigationDelegate = context.coordinator
        if let start { view.load(URLRequest(url: start)) }
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {
        context.coordinator.parent = self
    }

    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) {
        view.stopLoading()
        view.navigationDelegate = nil
        let store = view.configuration.websiteDataStore
        store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) { }
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate {
        var parent: SchoolSignInWebView

        init(_ parent: SchoolSignInWebView) { self.parent = parent }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
            let decision = parent.decide(navigationAction.request.url, navigationAction.targetFrame?.isMainFrame ?? true,
                                         navigationAction.navigationType == .linkActivated)
            switch decision {
            case .allow: return .allow
            case .ignore: return .cancel
            case .linkElsewhere, .signInElsewhere:
                parent.onRefused(decision)
                return .cancel
            }
        }

        func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
            parent.onAddress(webView.url)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            parent.onAddress(webView.url)
            guard parent.mayBeSignedIn(webView.url) else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                let taken = cookies.map {
                    MAISSignInPolicy.Cookie(name: $0.name, value: $0.value, domain: $0.domain, path: $0.path, isSecure: $0.isSecure)
                }
                MainActor.assumeIsolated { self?.parent.onCookies(taken) }   // WebKit calls back on the main thread
            }
        }
    }
}

extension SchoolSignInWebView {
    /// MAIS: the student host only (`MAISSignInPolicy`).
    init(university: MAISUniversity, onAddress: @escaping @MainActor (URL?) -> Void,
         onRefused: @escaping @MainActor (MAISSignInPolicy.Navigation) -> Void,
         onCookies: @escaping @MainActor ([MAISSignInPolicy.Cookie]) -> Void) {
        self.init(start: university.signInPage.flatMap { MAISSignInPolicy.allows($0, university: university) ? $0 : nil },
                  decide: { MAISSignInPolicy.navigation(to: $0, isMainFrame: $1, isLinkTap: $2, university: university) },
                  mayBeSignedIn: { MAISSignInPolicy.mayBeSignedIn($0, university: university) },
                  onAddress: onAddress, onRefused: onRefused, onCookies: onCookies)
    }

    /// AIS: the university's host and the sign-in hosts the core lists for it (`AISSignInPolicy`); `shouldCheck` is the sheet's
    /// `AISSignInGate` (never the opening page, nothing after a failed check).
    init(university: AISUniversity, shouldCheck: @escaping @MainActor (URL?) -> Bool, onAddress: @escaping @MainActor (URL?) -> Void,
         onRefused: @escaping @MainActor (MAISSignInPolicy.Navigation) -> Void,
         onCookies: @escaping @MainActor ([MAISSignInPolicy.Cookie]) -> Void) {
        self.init(start: AISSignInPolicy.allows(university.signInURL, university: university) ? university.signInURL : nil,
                  decide: { AISSignInPolicy.navigation(to: $0, isMainFrame: $1, isLinkTap: $2, university: university) },
                  mayBeSignedIn: shouldCheck, onAddress: onAddress, onRefused: onRefused, onCookies: onCookies)
    }
}
