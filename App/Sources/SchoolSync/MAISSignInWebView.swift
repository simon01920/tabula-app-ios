// The university's own sign-in page in a web view (SECURITY_REQUIREMENTS S7, SCHOOL_SYNC_MAIS §2). Tabula never sees the
// password: no script of ours runs in the page, nothing reads the form, no autofill of ours. The store is non-persistent and
// is emptied when the view goes; only https pages on the university's student host open (`MAISSignInPolicy.allows`). After a
// student page has loaded, the cookies go to `onCookies`, which proves the session by reading the home page itself; then the
// caller removes this view, and with it the web view and its store.
// Certificate errors: no authentication-challenge handler, so WebKit's default (cancel) applies. Inspection stays off.
// APIs (developer.apple.com, checked 2027-01-01): WKWebsiteDataStore.nonPersistent(), .allWebsiteDataTypes(),
//   removeData(ofTypes:modifiedSince:completionHandler:), WKHTTPCookieStore.getAllCookies(_:), WKWebView.isInspectable (iOS 16.4,
//   default false), WKNavigationDelegate webView(_:decidePolicyFor:) async, webView(_:didFinish:).
import SwiftUI
import TimetableCore
import TimetableUI
import WebKit

struct MAISSignInWebView: UIViewRepresentable {
    let university: MAISUniversity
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
        if let page = university.signInPage, MAISSignInPolicy.allows(page, university: university) {
            view.load(URLRequest(url: page))
        }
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
        var parent: MAISSignInWebView

        init(_ parent: MAISSignInWebView) { self.parent = parent }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
            let decision = MAISSignInPolicy.navigation(to: navigationAction.request.url,
                                                       isMainFrame: navigationAction.targetFrame?.isMainFrame ?? true,
                                                       isLinkTap: navigationAction.navigationType == .linkActivated,
                                                       university: parent.university)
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
            guard MAISSignInPolicy.mayBeSignedIn(webView.url, university: parent.university) else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                let taken = cookies.map {
                    MAISSignInPolicy.Cookie(name: $0.name, value: $0.value, domain: $0.domain, path: $0.path, isSecure: $0.isSecure)
                }
                MainActor.assumeIsolated { self?.parent.onCookies(taken) }   // WebKit calls back on the main thread
            }
        }
    }
}
