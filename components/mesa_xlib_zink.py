#!/usr/bin/env python3
"""AleksOS: доработка Mesa для libGL «xlib» + zink (запускается в mesa.yml перед сборкой).

В обычной Mesa zink показывает кадр только через swapchain Vulkan (kopper), а libGL «xlib»
его не создаёт. Поэтому SwapBuffers ничего не выводил: OpenGL-окна (Qt, Layerforge…) были чёрными,
хотя с softpipe всё видно. В Winlator (Zink 22) это решено так же: готовый кадр читается обратно
и показывается через sw winsys (XShmPutImage), как это делает softpipe.

Использование: python3 mesa_xlib_zink.py <папка исходников Mesa>
"""
import sys
from pathlib import Path

src = Path(sys.argv[1])


def patch(rel, old, new, count=1):
    path = src / rel
    text = path.read_text(encoding="utf-8")
    found = text.count(old)
    if found != count:
        # сообщения латиницей: в контейнере сборки может не быть русской локали
        sys.exit(f"mesa_xlib_zink: {rel}: expected {count} match(es), found {found}:\n{old.encode('ascii', 'replace').decode()}")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text.replace(old, new))
    print(f"mesa_xlib_zink: patched {rel}")


# 1. Поля: sw winsys у экрана zink и копия кадра (displaytarget) у текстуры окна
patch("src/gallium/drivers/zink/zink_types.h",
      "struct zink_resource {\n   struct threaded_resource base;\n\n   enum pipe_format internal_format:16;\n\n"
      "   struct zink_resource_object *obj;\n",
      "struct sw_displaytarget;\n"
      "struct zink_resource {\n   struct threaded_resource base;\n\n   enum pipe_format internal_format:16;\n\n"
      "   struct zink_resource_object *obj;\n"
      "   /* AleksOS: копия кадра для показа через sw winsys (libGL «xlib») */\n"
      "   struct sw_displaytarget *sw_dt;\n"
      "   unsigned sw_dt_stride, sw_dt_width, sw_dt_height;\n")
patch("src/gallium/drivers/zink/zink_types.h",
      "struct zink_screen {\n   struct pipe_screen base;\n",
      "struct sw_winsys;\n"
      "struct zink_screen {\n   struct pipe_screen base;\n"
      "   struct sw_winsys *sw_winsys; /* AleksOS: libGL «xlib» — показ кадра через sw winsys */\n")

# 2. Экран zink запоминает sw winsys (раньше он просто отбрасывался)
patch("src/gallium/drivers/zink/zink_screen.c",
      "   struct zink_screen *ret = zink_internal_create_screen(config, -1, -1, 0);\n"
      "   if (ret) {\n      ret->drm_fd = -1;\n   }\n",
      "   struct zink_screen *ret = zink_internal_create_screen(config, -1, -1, 0);\n"
      "   if (ret) {\n      ret->drm_fd = -1;\n      ret->sw_winsys = winsys;\n   }\n")

# 3. Показ кадра: читаем текстуру окна и отдаём её sw winsys (XShmPutImage / XPutImage)
patch("src/gallium/drivers/zink/zink_screen.c",
      '#include "util/xmlconfig.h"\n',
      '#include "util/xmlconfig.h"\n#include "util/u_inlines.h"\n#include "util/u_math.h"\n'
      '#include "util/simple_mtx.h"\n#include "frontend/sw_winsys.h"\n')
patch("src/gallium/drivers/zink/zink_screen.c",
      "static void\nzink_flush_frontbuffer(struct pipe_screen *pscreen,\n",
      r"""/* AleksOS: у окна X11 из libGL «xlib» нет swapchain Vulkan — читаем готовый кадр
 * и показываем его через sw winsys, как softpipe (так же сделано в Zink 22 из Winlator). */
static simple_mtx_t zink_sw_display_lock = SIMPLE_MTX_INITIALIZER;

static void
zink_sw_display(struct zink_screen *screen, struct pipe_context *pctx,
                struct zink_resource *res, unsigned level, unsigned layer,
                void *drawable, unsigned nboxes, struct pipe_box *box)
{
   struct sw_winsys *ws = screen->sw_winsys;
   struct pipe_resource *pres = &res->base.b;
   unsigned w = u_minify(pres->width0, level);
   unsigned h = u_minify(pres->height0, level);
   struct pipe_transfer *xfer = NULL;

   if (!w || !h || pres->target == PIPE_BUFFER || util_format_is_depth_or_stencil(pres->format))
      return;

   simple_mtx_lock(&zink_sw_display_lock);
   if (res->sw_dt && (res->sw_dt_width != w || res->sw_dt_height != h)) {
      ws->displaytarget_destroy(ws, res->sw_dt);
      res->sw_dt = NULL;
   }
   if (!res->sw_dt) {
      res->sw_dt = ws->displaytarget_create(ws, PIPE_BIND_DISPLAY_TARGET, pres->format, w, h, 64,
                                            NULL, &res->sw_dt_stride);
      res->sw_dt_width = w;
      res->sw_dt_height = h;
   }
   if (res->sw_dt) {
      void *src = pipe_texture_map(pctx, pres, level, layer, PIPE_MAP_READ, 0, 0, w, h, &xfer);
      if (src) {
         void *dst = ws->displaytarget_map(ws, res->sw_dt, PIPE_MAP_WRITE);
         if (dst) {
            util_copy_rect(dst, pres->format, res->sw_dt_stride, 0, 0, w, h, src, xfer->stride, 0, 0);
            ws->displaytarget_unmap(ws, res->sw_dt);
         }
         pipe_texture_unmap(pctx, xfer);
         if (dst)
            ws->displaytarget_display(ws, res->sw_dt, drawable, nboxes, box);
      }
   }
   simple_mtx_unlock(&zink_sw_display_lock);
}

static void
zink_flush_frontbuffer(struct pipe_screen *pscreen,
""")
patch("src/gallium/drivers/zink/zink_screen.c",
      "   /* if the surface is no longer a swapchain, this is a no-op */\n"
      "   if (!zink_is_swapchain(res))\n      return;\n",
      "   /* if the surface is no longer a swapchain, this is a no-op */\n"
      "   if (!zink_is_swapchain(res)) {\n"
      "      /* AleksOS: окно X11 без swapchain (libGL «xlib») — показываем кадр через sw winsys */\n"
      "      if (screen->sw_winsys && pctx)\n"
      "         zink_sw_display(screen, pctx, res, level, layer, winsys_drawable_handle, nboxes, sub_box);\n"
      "      return;\n   }\n")

# 4. Копия кадра удаляется вместе с текстурой
patch("src/gallium/drivers/zink/zink_resource.c",
      '#include "frontend/winsys_handle.h"\n',
      '#include "frontend/winsys_handle.h"\n#include "frontend/sw_winsys.h"\n')
patch("src/gallium/drivers/zink/zink_resource.c",
      "   free(res->modifiers);\n   zink_resource_object_reference(screen, &res->obj, NULL);\n"
      "   threaded_resource_deinit(pres);\n",
      "   if (res->sw_dt && screen->sw_winsys)\n"
      "      screen->sw_winsys->displaytarget_destroy(screen->sw_winsys, res->sw_dt);\n"
      "   free(res->modifiers);\n   zink_resource_object_reference(screen, &res->obj, NULL);\n"
      "   threaded_resource_deinit(pres);\n")

# 5. SwapBuffers в libGL «xlib» вызывает показ без контекста (st == NULL), а zink нужен контекст,
#    чтобы прочитать кадр: берём служебный контекст дисплея (тот же, что для копирования буферов)
patch("src/gallium/frontends/glx/xlib/xm_st.c",
      "   struct pipe_context *pctx = st ? st->pipe : NULL;\n",
      "   /* AleksOS: zink читает кадр через контекст — при SwapBuffers берём служебный контекст дисплея */\n"
      "   struct pipe_context *pctx = st ? st->pipe : xmesa_get_context(drawable);\n")
