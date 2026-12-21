import SwiftUI

/** Sign in once; the token stays in the Keychain. Nothing about the server is built into the app. */
struct LoginView: View {
    var onDone: () -> Void
    @State private var server = ""
    @State private var user = ""
    @State private var password = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        VStack(spacing: 18) {
            Spacer()
            Wordmark().frame(width: 170)
            Text("سجّل دخولك بحساب Emby").font(.plex(15)).foregroundStyle(Theme.dim)
            VStack(spacing: 12) {
                field("عنوان السيرفر", text: $server, keyboard: .URL)
                field("اسم المستخدم", text: $user)
                SecureField("كلمة المرور", text: $password)
                    .textContentType(.password)
                    .modifier(FieldStyle())
            }
            .padding(.top, 10)
            if let error { Text(error).font(.plex(13)).foregroundStyle(Theme.error).multilineTextAlignment(.center) }
            PillButton(title: busy ? "لحظة…" : "دخول", primary: true) { Task { await login() } }
                .disabled(busy || server.isEmpty || user.isEmpty)
            if busy { Skeleton().frame(height: 6).breathing() }
            Spacer()
            Spacer()
        }
        .padding(24)
    }

    private func field(_ title: String, text: Binding<String>, keyboard: UIKeyboardType = .default) -> some View {
        TextField(title, text: text)
            .keyboardType(keyboard)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .modifier(FieldStyle())
    }

    private func login() async {
        busy = true
        error = nil
        do {
            try await Emby.shared.login(server: server, user: user, password: password)
            password = ""
            onDone()
        } catch let e as EmbyError where e.code == 401 {
            error = "اسم المستخدم أو كلمة المرور غلط"
        } catch {
            self.error = "ما قدرت أوصل للسيرفر"
        }
        busy = false
    }
}

struct FieldStyle: ViewModifier {
    func body(content: Content) -> some View {
        content
            .font(.plex(15))
            .padding(.horizontal, 14).padding(.vertical, 12)
            .background(Theme.card, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .foregroundStyle(.white)
    }
}
