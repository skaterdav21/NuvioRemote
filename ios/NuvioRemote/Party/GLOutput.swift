import Libmpv
import OpenGLES
import QuartzCore
import UIKit

/// The picture through OpenGL ES, for iPads whose graphics chip can't do the usual way (Vulkan over Metal), like an
/// iPad Air 2. Drawing happens on its own queue; never in the background, where iOS ends an app that draws.
final class GLOutput {
    let layer = CAEAGLLayer()
    private let q = DispatchQueue(label: "party-gl", qos: .userInteractive)
    private let context: EAGLContext
    private var render: OpaquePointer?
    private var frame: GLuint = 0
    private var color: GLuint = 0
    private var size = CGSize.zero
    private var width: GLint = 0
    private var height: GLint = 0
    // Set on the main thread, read on `q`.
    private var wanted = CGSize.zero
    private var active = true

    init?() {
        guard let c = EAGLContext(api: .openGLES3) ?? EAGLContext(api: .openGLES2) else { return nil }
        context = c
        layer.isOpaque = true
        layer.backgroundColor = UIColor.black.cgColor
        layer.drawableProperties = [kEAGLDrawablePropertyRetainedBacking: false, kEAGLDrawablePropertyColorFormat: kEAGLColorFormatRGBA8]
        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: nil) { [weak self] _ in
            self?.q.sync {
                guard let self else { return }
                self.active = false
                EAGLContext.setCurrent(self.context)
                glFinish()
            }
        }
        center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: nil) { [weak self] _ in
            self?.q.async { self?.active = true; self?.draw(force: true) }
        }
    }

    /// Before the first file is loaded. False when mpv can't draw here either.
    func attach(_ mpv: OpaquePointer) -> Bool {
        q.sync {
            EAGLContext.setCurrent(context)
            var gl = mpv_opengl_init_params(get_proc_address: { _, name in
                guard let name, let b = CFBundleGetBundleWithIdentifier("com.apple.opengles" as CFString) else { return nil }
                return CFBundleGetFunctionPointerForName(b, CFStringCreateWithCString(nil, name, CFStringBuiltInEncodings.ASCII.rawValue))
            }, get_proc_address_ctx: nil)
            let api = strdup(MPV_RENDER_API_TYPE_OPENGL)
            defer { free(api) }
            let ok = withUnsafeMutablePointer(to: &gl) { g in
                var p = [mpv_render_param(type: MPV_RENDER_PARAM_API_TYPE, data: api),
                         mpv_render_param(type: MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, data: g), mpv_render_param()]
                return mpv_render_context_create(&render, mpv, &p) >= 0
            }
            guard ok, let render else { return false }
            // Lives as long as the app, like the player.
            mpv_render_context_set_update_callback(render, { ctx in
                guard let ctx else { return }
                let me = Unmanaged<GLOutput>.fromOpaque(ctx).takeUnretainedValue()
                me.q.async { me.draw(force: false) }
            }, Unmanaged.passUnretained(self).toOpaque())
            return true
        }
    }

    /// The view changed size (main thread).
    func resized() {
        let s = CGSize(width: layer.bounds.width * layer.contentsScale, height: layer.bounds.height * layer.contentsScale)
        q.async { self.wanted = s; self.draw(force: true) }
    }

    private func draw(force: Bool) {
        guard active, let render else { return }
        let news = mpv_render_context_update(render) & UInt64(MPV_RENDER_UPDATE_FRAME.rawValue) != 0
        guard news || force, wanted.width > 1, wanted.height > 1 else { return }
        EAGLContext.setCurrent(context)
        if wanted != size { allocate() }
        guard width > 0 else { return }
        var fbo = mpv_opengl_fbo(fbo: Int32(frame), w: width, h: height, internal_format: 0)
        var flip: CInt = 1
        withUnsafeMutablePointer(to: &fbo) { f in
            withUnsafeMutablePointer(to: &flip) { y in
                var p = [mpv_render_param(type: MPV_RENDER_PARAM_OPENGL_FBO, data: f), mpv_render_param(type: MPV_RENDER_PARAM_FLIP_Y, data: y), mpv_render_param()]
                _ = mpv_render_context_render(render, &p)
            }
        }
        glBindRenderbuffer(GLenum(GL_RENDERBUFFER), color)
        context.presentRenderbuffer(Int(GL_RENDERBUFFER))
        mpv_render_context_report_swap(render)
    }

    private func allocate() {
        size = wanted
        if frame == 0 { glGenFramebuffers(1, &frame); glGenRenderbuffers(1, &color) }
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), frame)
        glBindRenderbuffer(GLenum(GL_RENDERBUFFER), color)
        context.renderbufferStorage(Int(GL_RENDERBUFFER), from: layer)
        glFramebufferRenderbuffer(GLenum(GL_FRAMEBUFFER), GLenum(GL_COLOR_ATTACHMENT0), GLenum(GL_RENDERBUFFER), color)
        glGetRenderbufferParameteriv(GLenum(GL_RENDERBUFFER), GLenum(GL_RENDERBUFFER_WIDTH), &width)
        glGetRenderbufferParameteriv(GLenum(GL_RENDERBUFFER), GLenum(GL_RENDERBUFFER_HEIGHT), &height)
    }
}
