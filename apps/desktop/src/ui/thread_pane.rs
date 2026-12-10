use std::path::PathBuf;
use std::time::Duration;

use chrono::{Local, Utc};
use gpui::{
    ClipboardItem, CursorStyle, DispatchPhase, Div, DragMoveEvent, ExternalPaths, HitboxBehavior,
    MouseMoveEvent, ObjectFit, PathPromptOptions, Point, StyledImage, WeakEntity, anchored,
    deferred, hsla, img, white,
};

use nestodo_desktop::profile::comment_jpeg;
use nestodo_desktop::sync::Saved;
use nestodo_desktop::thread::{
    Comment, CommentImage, Entry, EventKind, MAX_COMMENT_IMAGES, TimelineItem, Via, by_day,
    image_count, link_path, may_have_link, sole_link_of,
};

use super::*;
use crate::ui::clamped_text::{ClampedText, TextHits};
use crate::ui::icon_picker::{UNREADABLE, told};
use crate::ui::markdown_view::markdown_view;
use crate::ui::text_selection::{Selectable, Selection};
use crate::ui::widgets::{MIN_WINDOW_WIDTH, pill, text_button};

const FETCH_DELAY: Duration = Duration::from_millis(150);
const AUTOSCROLL_TICK: Duration = Duration::from_millis(16);
const MIN_PANE_WIDTH: f32 = 320.;
const MIN_OUTLINE_WIDTH: f32 = MIN_WINDOW_WIDTH;
const RESIZER_WIDTH: f32 = 9.;
const QUOTE_ROOM: usize = 300;
const THUMBNAIL: f32 = 96.;
const ATTACHMENT: f32 = 56.;
const CARD_PICTURE_WIDTH: f32 = 64.;
const CARD_PICTURE_HEIGHT: f32 = 40.;
const CARD_TILE: f32 = 32.;
const UPLOAD_FAILED: &str = "Could not add the image.";

pub(super) fn pane_width(wanted: f32, viewport: Pixels) -> Pixels {
    let half = viewport / 2.;
    let narrowest = px(MIN_PANE_WIDTH).min(half);
    let widest = (viewport - px(MIN_OUTLINE_WIDTH)).max(half);
    px(wanted).max(narrowest).min(widest).round()
}

pub(super) struct PaneDrag {
    x: Pixels,
    from: Pixels,
    moved: bool,
}

pub(super) enum Picked {
    File(PathBuf),
    Pasted(Vec<u8>),
}

impl Picked {
    fn into_bytes(self) -> Option<Vec<u8>> {
        match self {
            Picked::File(path) => std::fs::read(path).ok(),
            Picked::Pasted(bytes) => Some(bytes),
        }
    }
}

#[derive(Clone)]
pub(super) struct Attachment {
    pub(super) ticket: u64,
    pub(super) preview: Option<Arc<Image>>,
    pub(super) image: Option<CommentImage>,
}

#[derive(Clone)]
pub(super) struct Picture {
    image: Arc<Image>,
    aspect: f32,
}

impl Picture {
    fn of(image: Arc<Image>) -> Self {
        let aspect = image::ImageReader::new(std::io::Cursor::new(&image.bytes))
            .with_guessed_format()
            .ok()
            .and_then(|reader| reader.into_dimensions().ok())
            .filter(|&(width, height)| width > 0 && height > 0)
            .map_or(1., |(width, height)| width as f32 / height as f32);
        Self { image, aspect }
    }

    fn thumbnail_width(&self) -> f32 {
        (THUMBNAIL * self.aspect).max(THUMBNAIL / 2.)
    }
}

pub(super) struct Thread {
    pub(super) key: Key,
    pub(super) items: Option<Vec<TimelineItem>>,
    pub(super) load_failed: bool,
    pub(super) local: Vec<Entry>,
    pub(super) editing: Option<u64>,
    pub(super) attachments: Vec<Attachment>,
    pub(super) problem: Option<String>,
    dropping: Option<(Vec<PathBuf>, Bounds<Pixels>)>,
    shown_done: bool,
    fetched: Option<u64>,
    changes: u64,
    loading: Option<Task<()>>,
    scroll: ScrollHandle,
    shown_entries: usize,
    selection: Option<Selection>,
    readable: HashMap<SharedString, Rc<Selectable>>,
    pressed_link: Option<(SharedString, String)>,
    pointer: Point<Pixels>,
    autoscrolling: bool,
}

#[derive(Default)]
pub(super) struct Draft {
    text: String,
    editing: Option<(u64, String)>,
    pending: Vec<Entry>,
    attachments: Vec<Attachment>,
}

impl Draft {
    fn is_empty(&self) -> bool {
        self.text.is_empty()
            && self.editing.is_none()
            && self.pending.is_empty()
            && self.attachments.is_empty()
    }
}

fn is_ticket(entry: &Entry, ticket: u64) -> bool {
    matches!(entry, Entry::Pending { ticket: pending, .. } if *pending == ticket)
}

impl Thread {
    fn new(key: &str, done: bool) -> Self {
        Thread {
            key: key.to_owned(),
            items: None,
            load_failed: false,
            local: Vec::new(),
            editing: None,
            attachments: Vec::new(),
            problem: None,
            dropping: None,
            shown_done: done,
            fetched: None,
            changes: 0,
            loading: None,
            scroll: ScrollHandle::new(),
            shown_entries: 0,
            selection: None,
            readable: HashMap::new(),
            pressed_link: None,
            pointer: Point::default(),
            autoscrolling: false,
        }
    }

    pub(super) fn entries(&self) -> Vec<Entry> {
        self.items
            .iter()
            .flatten()
            .cloned()
            .map(Entry::Logged)
            .chain(self.local.iter().cloned())
            .collect()
    }

    fn comment(&self, id: u64) -> Option<&Comment> {
        self.items.iter().flatten().find_map(|item| match item {
            TimelineItem::Comment(comment) if comment.id == id => Some(comment),
            _ => None,
        })
    }

    fn comment_mut(&mut self, id: u64) -> Option<&mut Comment> {
        self.items.iter_mut().flatten().find_map(|item| match item {
            TimelineItem::Comment(comment) if comment.id == id => Some(comment),
            _ => None,
        })
    }

    fn follow_pointer(&mut self) -> bool {
        let viewport = self.scroll.bounds();
        let Some(selection) = self
            .selection
            .as_mut()
            .filter(|selection| selection.dragging)
        else {
            return false;
        };
        let Some(text) = self.readable.get(&selection.owner) else {
            return false;
        };
        let y = self
            .pointer
            .y
            .min(viewport.bottom() - px(1.))
            .max(viewport.top());
        selection.drag_to(text.offset_for(point(self.pointer.x, y)), text);
        viewport.size.height > px(0.)
            && (self.pointer.y < viewport.top() || self.pointer.y > viewport.bottom())
    }
}

fn text_overlay(owner: SharedString, view: WeakEntity<OutlineView>) -> impl IntoElement {
    canvas(
        |bounds, window, _| window.insert_hitbox(bounds, HitboxBehavior::Normal),
        move |_, hitbox, window, _| {
            window.set_cursor_style(CursorStyle::IBeam, &hitbox);
            window.on_mouse_event(move |event: &MouseDownEvent, phase, window, cx| {
                if event.button != MouseButton::Left {
                    return;
                }
                if !hitbox.is_hovered(window) {
                    if phase == DispatchPhase::Capture {
                        view.update(cx, |this, cx| this.forget_text(&owner, cx))
                            .ok();
                    }
                } else if phase == DispatchPhase::Bubble && !window.default_prevented() {
                    view.update(cx, |this, cx| this.press_text(&owner, event, window, cx))
                        .ok();
                    window.prevent_default();
                }
            });
        },
    )
    .absolute()
    .top_0()
    .left_0()
    .size_full()
}

fn drag_tracker(view: WeakEntity<OutlineView>, resizing: bool) -> impl IntoElement {
    canvas(
        |_, _, _| {},
        move |_, (), window, _| {
            if resizing {
                window.set_window_cursor_style(CursorStyle::ResizeColumn);
            }
            window.on_mouse_event({
                let view = view.clone();
                move |event: &MouseMoveEvent, phase, window, cx| {
                    if phase == DispatchPhase::Bubble {
                        view.update(cx, |this, cx| {
                            this.drag_text(event, cx);
                            this.drag_pane_edge(event, window, cx);
                        })
                        .ok();
                    }
                }
            });
            window.on_mouse_event(move |event: &MouseUpEvent, phase, _, cx| {
                if phase == DispatchPhase::Bubble && event.button == MouseButton::Left {
                    let dragging = cx.has_active_drag();
                    view.update(cx, |this, cx| {
                        this.release_text(event.position, cx);
                        this.release_pane_edge(cx);
                        this.finish_drop(event.position, dragging, cx);
                    })
                    .ok();
                }
            });
        },
    )
    .absolute()
    .size_full()
}

fn quoted(body: &str) -> String {
    let mut chars = body.chars();
    let shown: String = chars.by_ref().take(QUOTE_ROOM).collect();
    if chars.next().is_some() {
        format!("{shown}\u{2026}")
    } else {
        shown
    }
}

fn rail(first: bool, last: bool, color: Hsla) -> Option<Div> {
    if first && last {
        return None;
    }
    let rail = div().absolute().left(px(5.)).w(px(2.)).bg(color);
    Some(match (first, last) {
        (true, _) => rail.top(px(10.)).bottom_0(),
        (_, true) => rail.top_0().h(px(10.)),
        _ => rail.top_0().bottom_0(),
    })
}

fn dot(colors: &Theme) -> Div {
    div()
        .flex_none()
        .size(px(12.))
        .mt(px(4.))
        .rounded_full()
        .border_2()
        .border_color(colors.node)
        .bg(colors.bg)
}

impl OutlineView {
    pub fn open_comments(&mut self, key: &str, window: &mut Window, cx: &mut Context<Self>) {
        if !self.outline.contains(key) {
            return;
        }
        self.leave_editor(window, cx);
        self.editing = None;
        self.show_thread(key, cx);
        let read_only = self.sync.failed;
        let composer = self.composer.clone();
        composer.update(cx, |field, cx| {
            let text = field.text().to_string();
            field.set_text(&text, text.len(), cx);
            field.set_read_only(read_only, cx);
        });
        window.focus(&composer.focus_handle(cx), cx);
        cx.notify();
    }

    pub(super) fn show_thread(&mut self, key: &str, cx: &mut Context<Self>) {
        if self.thread.as_ref().is_some_and(|thread| thread.key == key) {
            return;
        }
        self.park_thread(cx);
        let done = self.outline.get(key).is_some_and(|item| item.done);
        let draft = self.drafts.remove(key).unwrap_or_default();
        let mut thread = Thread::new(key, done);
        thread.local = draft.pending;
        thread.attachments = draft.attachments;
        thread.editing = draft.editing.as_ref().map(|(id, _)| *id);
        self.thread = Some(thread);
        let read_only = self.sync.failed;
        let edit = draft.editing.map_or_default(|(_, text)| text);
        for (field, text) in [(&self.composer, draft.text), (&self.comment_field, edit)] {
            field.update(cx, |field, cx| {
                field.set_text(&text, text.len(), cx);
                field.set_read_only(read_only, cx);
            });
        }
        self.fetch_thread(cx);
    }

    fn park_thread(&mut self, cx: &App) {
        let Some(thread) = self.thread.take() else {
            return;
        };
        let draft = Draft {
            text: self.composer.read(cx).text().to_string(),
            editing: thread
                .editing
                .map(|id| (id, self.comment_field.read(cx).text().to_string())),
            pending: thread
                .local
                .into_iter()
                .filter(|entry| matches!(entry, Entry::Pending { .. }))
                .collect(),
            attachments: thread.attachments,
        };
        if draft.is_empty() {
            self.drafts.remove(&thread.key);
        } else {
            self.drafts.insert(thread.key, draft);
        }
    }

    pub(super) fn follow_caret(&mut self, key: &str, cx: &mut Context<Self>) {
        if self.thread.as_ref().is_some_and(|thread| thread.key != key) {
            self.show_thread(key, cx);
        }
    }

    fn close_comments(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(key) = self.thread.as_ref().map(|thread| thread.key.clone()) else {
            return;
        };
        self.park_thread(cx);
        self.focus_row(Focus { key, pos: END }, window, cx);
        cx.notify();
    }

    fn back_to_item(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(key) = self.thread.as_ref().map(|thread| thread.key.clone()) else {
            return;
        };
        self.focus_row(
            Focus {
                key: key.clone(),
                pos: END,
            },
            window,
            cx,
        );
        if self.editing.as_ref() != Some(&key) {
            window.focus(&self.focus_handle, cx);
        }
    }

    pub(super) fn refresh_thread(&mut self, cx: &mut Context<Self>) {
        if self.thread.is_some() && !self.sync.pending() {
            self.fetch_thread(cx);
        }
    }

    fn fetch_thread(&mut self, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(id) = self.sync.id_of(&thread.key) else {
            if thread.items.is_none() {
                thread.items = Some(Vec::new());
            }
            return;
        };
        thread.fetched = Some(id);
        let key = thread.key.clone();
        let changes = thread.changes;
        let backend = self.backend.clone();
        thread.loading = Some(cx.spawn(async move |this, cx| {
            cx.background_executor().timer(FETCH_DELAY).await;
            let latest = cx
                .background_spawn(async move { backend.timeline(id) })
                .await;
            this.update(cx, |this, cx| this.thread_loaded(&key, changes, latest, cx))
                .ok();
        }));
    }

    fn thread_loaded(
        &mut self,
        key: &str,
        changes: u64,
        latest: Result<Vec<TimelineItem>, Error>,
        cx: &mut Context<Self>,
    ) {
        let Some(thread) = self.thread.as_ref().filter(|thread| thread.key == key) else {
            return;
        };
        if thread.changes != changes {
            self.fetch_thread(cx);
            return;
        }
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        match latest {
            Ok(items) => {
                thread.items = Some(items);
                thread.load_failed = false;
                thread
                    .local
                    .retain(|entry| matches!(entry, Entry::Pending { .. }));
            }
            Err(_) => thread.load_failed = true,
        }
        self.want_pictures(cx);
        self.want_link_previews(cx);
        cx.notify();
    }

    fn want_pictures(&mut self, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_ref() else {
            return;
        };
        let mut missing: Vec<CommentImage> = Vec::new();
        for item in thread.items.iter().flatten() {
            let TimelineItem::Comment(comment) = item else {
                continue;
            };
            for image in &comment.images {
                let known = self.pictures.contains_key(&image.id)
                    || self.asked_pictures.contains(&image.id)
                    || missing.iter().any(|asked| asked.id == image.id);
                if !known {
                    missing.push(image.clone());
                }
            }
        }
        if missing.is_empty() {
            return;
        }
        self.asked_pictures
            .extend(missing.iter().map(|image| image.id.clone()));
        let backend = self.backend.clone();
        cx.spawn(async move |this, cx| {
            let fetched: Vec<(String, Option<Picture>)> = cx
                .background_spawn(async move {
                    missing
                        .into_iter()
                        .map(|image| {
                            let picture = backend
                                .comment_image(&image.url)
                                .ok()
                                .and_then(decode_image)
                                .map(Picture::of);
                            (image.id, picture)
                        })
                        .collect()
                })
                .await;
            this.update(cx, |this, cx| {
                for (id, picture) in fetched {
                    match picture {
                        Some(picture) => {
                            this.pictures.insert(id, picture);
                        }
                        None => {
                            this.asked_pictures.remove(&id);
                        }
                    }
                }
                cx.notify();
            })
            .ok();
        })
        .detach();
    }

    fn want_link_previews(&mut self, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_ref() else {
            return;
        };
        let mut missing: Vec<(u64, String)> = Vec::new();
        for item in thread.items.iter().flatten() {
            let TimelineItem::Comment(comment) = item else {
                continue;
            };
            if thread.editing == Some(comment.id) || !may_have_link(&comment.body) {
                continue;
            }
            let key = (comment.id, comment.body.clone());
            if !self.link_previews.contains_key(&key) && !self.asked_link_previews.contains(&key) {
                missing.push(key);
            }
        }
        self.asked_link_previews.extend(missing.iter().cloned());
        for key in missing {
            let backend = self.backend.clone();
            cx.spawn(async move |this, cx| {
                let id = key.0;
                let found = cx
                    .background_spawn(async move { backend.link_preview(id) })
                    .await;
                this.update(cx, |this, cx| {
                    this.asked_link_previews.remove(&key);
                    if let Ok(preview) = found {
                        this.link_previews.insert(key, preview);
                        this.want_link_pictures(cx);
                    }
                    cx.notify();
                })
                .ok();
            })
            .detach();
        }
        self.want_link_pictures(cx);
    }

    fn want_link_pictures(&mut self, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_ref() else {
            return;
        };
        let mut missing: Vec<String> = Vec::new();
        for item in thread.items.iter().flatten() {
            let TimelineItem::Comment(comment) = item else {
                continue;
            };
            let Some(Some(LinkPreview {
                image: Some(url), ..
            })) = self.link_previews.get(&(comment.id, comment.body.clone()))
            else {
                continue;
            };
            let known = self.link_pictures.contains_key(url)
                || self.asked_link_pictures.contains(url)
                || missing.contains(url);
            if !known {
                missing.push(url.clone());
            }
        }
        if missing.is_empty() {
            return;
        }
        self.asked_link_pictures.extend(missing.iter().cloned());
        let backend = self.backend.clone();
        cx.spawn(async move |this, cx| {
            let fetched: Vec<(String, Option<Arc<Image>>)> = cx
                .background_spawn(async move {
                    missing
                        .into_iter()
                        .map(|url| {
                            let picture =
                                backend.link_preview_image(&url).ok().and_then(decode_image);
                            (url, picture)
                        })
                        .collect()
                })
                .await;
            this.update(cx, |this, cx| {
                for (url, picture) in fetched {
                    match picture {
                        Some(picture) => {
                            this.link_pictures.insert(url, picture);
                        }
                        None => {
                            this.asked_link_pictures.remove(&url);
                        }
                    }
                }
                cx.notify();
            })
            .ok();
        })
        .detach();
    }

    fn attachments_of(&mut self, key: &str) -> Option<&mut Vec<Attachment>> {
        if self.thread.as_ref().is_some_and(|thread| thread.key == key) {
            return self.thread.as_mut().map(|thread| &mut thread.attachments);
        }
        self.drafts.get_mut(key).map(|draft| &mut draft.attachments)
    }

    pub(super) fn attach(&mut self, picked: Vec<Picked>, cx: &mut Context<Self>) {
        if self.sync.failed || picked.is_empty() {
            return;
        }
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let room = MAX_COMMENT_IMAGES.saturating_sub(thread.attachments.len());
        thread.problem = (picked.len() > room)
            .then(|| format!("A comment can have up to {MAX_COMMENT_IMAGES} images"));
        let key = thread.key.clone();
        for source in picked.into_iter().take(room) {
            self.attachments_made += 1;
            let ticket = self.attachments_made;
            if let Some(thread) = self.thread.as_mut() {
                thread.attachments.push(Attachment {
                    ticket,
                    preview: None,
                    image: None,
                });
            }
            self.upload_picture(key.clone(), ticket, source, cx);
        }
        cx.notify();
    }

    fn upload_picture(&mut self, key: Key, ticket: u64, source: Picked, cx: &mut Context<Self>) {
        let backend = self.backend.clone();
        cx.spawn(async move |this, cx| {
            let prepared = cx
                .background_spawn(async move {
                    let jpeg = comment_jpeg(&source.into_bytes()?).ok()?;
                    let preview = decode_image(jpeg.clone())?;
                    Some((jpeg, preview))
                })
                .await;
            let Some((jpeg, preview)) = prepared else {
                this.update(cx, |this, cx| {
                    this.attachment_failed(&key, ticket, UNREADABLE.to_owned(), cx);
                })
                .ok();
                return;
            };
            let wanted = this
                .update(cx, |this, cx| {
                    this.attachment_previewed(&key, ticket, preview.clone(), cx)
                })
                .unwrap_or(false);
            if !wanted {
                return;
            }
            let uploaded = cx
                .background_spawn(async move { backend.add_comment_image(&jpeg) })
                .await;
            this.update(cx, |this, cx| match uploaded {
                Ok(image) => this.attachment_uploaded(&key, ticket, image, preview, cx),
                Err(error) => {
                    this.attachment_failed(&key, ticket, told(&error, UPLOAD_FAILED), cx);
                }
            })
            .ok();
        })
        .detach();
    }

    fn attachment_previewed(
        &mut self,
        key: &str,
        ticket: u64,
        preview: Arc<Image>,
        cx: &mut Context<Self>,
    ) -> bool {
        let Some(attachment) = self
            .attachments_of(key)
            .and_then(|attachments| attachments.iter_mut().find(|known| known.ticket == ticket))
        else {
            return false;
        };
        attachment.preview = Some(preview);
        cx.notify();
        true
    }

    fn attachment_uploaded(
        &mut self,
        key: &str,
        ticket: u64,
        image: CommentImage,
        preview: Arc<Image>,
        cx: &mut Context<Self>,
    ) {
        let Some(attachment) = self
            .attachments_of(key)
            .and_then(|attachments| attachments.iter_mut().find(|known| known.ticket == ticket))
        else {
            return;
        };
        attachment.image = Some(image.clone());
        self.pictures.insert(image.id, Picture::of(preview));
        cx.notify();
    }

    fn attachment_failed(
        &mut self,
        key: &str,
        ticket: u64,
        problem: String,
        cx: &mut Context<Self>,
    ) {
        self.forget_attachment(key, ticket);
        if let Some(thread) = self.thread.as_mut().filter(|thread| thread.key == key) {
            thread.problem = Some(problem);
        }
        cx.notify();
    }

    fn forget_attachment(&mut self, key: &str, ticket: u64) {
        if let Some(attachments) = self.attachments_of(key) {
            attachments.retain(|attachment| attachment.ticket != ticket);
        }
        if self.drafts.get(key).is_some_and(Draft::is_empty) {
            self.drafts.remove(key);
        }
    }

    fn detach(&mut self, ticket: u64, cx: &mut Context<Self>) {
        let Some(key) = self.thread.as_ref().map(|thread| thread.key.clone()) else {
            return;
        };
        self.forget_attachment(&key, ticket);
        cx.notify();
    }

    fn choose_pictures(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if self.sync.failed {
            return;
        }
        let chosen = cx.prompt_for_paths(PathPromptOptions {
            files: true,
            directories: false,
            multiple: true,
            prompt: Some("Add".into()),
        });
        cx.spawn_in(window, async move |this, cx| {
            let Ok(Ok(Some(paths))) = chosen.await else {
                return;
            };
            this.update_in(cx, |this, window, cx| {
                this.attach(paths.into_iter().map(Picked::File).collect(), cx);
                if this.thread.is_some() {
                    window.focus(&this.composer.focus_handle(cx), cx);
                }
            })
            .ok();
        })
        .detach();
    }

    pub(super) fn on_composer_event(
        &mut self,
        _: Entity<TextField>,
        event: &FieldEvent,
        cx: &mut Context<Self>,
    ) {
        if let FieldEvent::PastedImages(images) = event {
            self.attach(images.iter().cloned().map(Picked::Pasted).collect(), cx);
        }
        cx.notify();
    }

    fn follow_drop(&mut self, event: &DragMoveEvent<ExternalPaths>, cx: &mut Context<Self>) {
        let over = event.bounds.contains(&event.event.position);
        let paths = over.then(|| event.drag(cx).paths().to_vec());
        if let Some(thread) = self.thread.as_mut() {
            thread.dropping = paths.map(|paths| (paths, event.bounds));
        }
    }

    fn finish_drop(&mut self, position: Point<Pixels>, dragging: bool, cx: &mut Context<Self>) {
        let Some((paths, bounds)) = self
            .thread
            .as_mut()
            .and_then(|thread| thread.dropping.take())
        else {
            return;
        };
        if dragging && bounds.contains(&position) {
            self.attach(paths.into_iter().map(Picked::File).collect(), cx);
        }
    }

    fn view_picture(&mut self, picture: Arc<Image>, window: &mut Window, cx: &mut Context<Self>) {
        self.viewing = Some(picture);
        window.focus(&self.picture_focus, cx);
        cx.notify();
    }

    fn close_picture(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if self.viewing.take().is_none() {
            return;
        }
        if self.thread.is_some() {
            window.focus(&self.composer.focus_handle(cx), cx);
        } else {
            window.focus(&self.focus_handle, cx);
        }
        cx.notify();
    }

    fn on_close_image(&mut self, _: &CloseImage, window: &mut Window, cx: &mut Context<Self>) {
        self.close_picture(window, cx);
    }

    pub(super) fn sync_thread(&mut self, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_ref() else {
            return;
        };
        let Some(done) = self.outline.get(&thread.key).map(|item| item.done) else {
            self.thread = None;
            return;
        };
        let id = self.sync.id_of(&thread.key);
        let unfetched = id.is_some() && id != thread.fetched && !self.sync.pending();
        if let Some(thread) = self.thread.as_mut()
            && thread.shown_done != done
        {
            thread.shown_done = done;
            thread.local.push(Entry::Logged(TimelineItem::Event {
                kind: if done {
                    EventKind::Completed
                } else {
                    EventKind::Reopened
                },
                at: Utc::now(),
            }));
        }
        if unfetched {
            self.fetch_thread(cx);
        }
    }

    fn count_comments(&mut self, key: &str, delta: i64) {
        let Some(count) = self.outline.get(key).map(|item| item.comments) else {
            return;
        };
        self.outline = set_comments(&self.outline, key, count.saturating_add_signed(delta));
    }

    pub(super) fn post_comment(&mut self, cx: &mut Context<Self>) {
        if self.sync.failed {
            return;
        }
        let composer = self.composer.read(cx);
        if composer.is_composing() {
            return;
        }
        let body = composer.text().trim().to_string();
        let Some(thread) = self
            .thread
            .as_ref()
            .filter(|thread| self.outline.contains(&thread.key))
        else {
            return;
        };
        let uploading = thread
            .attachments
            .iter()
            .any(|attachment| attachment.image.is_none());
        if uploading || (body.is_empty() && thread.attachments.is_empty()) {
            return;
        }
        let key = thread.key.clone();
        let images: Vec<CommentImage> = thread
            .attachments
            .iter()
            .filter_map(|attachment| attachment.image.clone())
            .collect();
        let ids: Vec<String> = images.iter().map(|image| image.id.clone()).collect();
        let ticket = self.sync.comment(&key, &body, &ids);
        if let Some(thread) = self.thread.as_mut() {
            thread.local.push(Entry::Pending {
                ticket,
                body,
                at: Utc::now(),
                images,
            });
            thread.attachments.clear();
            thread.problem = None;
            thread.changes += 1;
        }
        self.composer
            .update(cx, |field, cx| field.set_text("", 0, cx));
        self.count_comments(&key, 1);
        self.pump(cx);
        cx.notify();
    }

    fn check_todo(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(key) = self
            .thread
            .as_ref()
            .map(|thread| thread.key.clone())
            .filter(|key| self.outline.contains(key))
        else {
            return;
        };
        let target = key.clone();
        self.confirm_done(&key, window, cx, move |this, window, cx| {
            let before = this.focused(cx);
            let change = toggle_done(&this.outline, &target);
            this.apply(Some(change), None, before, window, cx);
        });
    }

    pub(super) fn comment_saved(&mut self, saved: Saved, cx: &mut Context<Self>) {
        match saved {
            Saved::Posted {
                key,
                ticket,
                comment,
            } => {
                let Some(thread) = self.thread.as_mut().filter(|thread| thread.key == key) else {
                    if let Some(draft) = self.drafts.get_mut(&key) {
                        draft.pending.retain(|entry| !is_ticket(entry, ticket));
                        if draft.is_empty() {
                            self.drafts.remove(&key);
                        }
                    }
                    return;
                };
                let before = thread.local.len();
                thread.local.retain(|entry| !is_ticket(entry, ticket));
                if thread.local.len() == before {
                    return;
                }
                let items = thread.items.get_or_insert_with(Vec::new);
                let known = items.iter().any(
                    |item| matches!(item, TimelineItem::Comment(known) if known.id == comment.id),
                );
                if !known {
                    items.push(TimelineItem::Comment(comment));
                }
                self.want_pictures(cx);
                self.want_link_previews(cx);
            }
            Saved::Edited(comment) => {
                if let Some(known) = self
                    .thread
                    .as_mut()
                    .and_then(|thread| thread.comment_mut(comment.id))
                {
                    *known = comment;
                }
                self.want_link_previews(cx);
            }
        }
        cx.notify();
    }

    fn start_edit(&mut self, id: u64, window: &mut Window, cx: &mut Context<Self>) {
        if self.sync.failed {
            return;
        }
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(body) = thread.comment(id).map(|comment| comment.body.clone()) else {
            return;
        };
        thread.editing = Some(id);
        let field = self.comment_field.clone();
        field.update(cx, |field, cx| field.set_text(&body, body.len(), cx));
        window.focus(&field.focus_handle(cx), cx);
        cx.notify();
    }

    fn save_comment(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if self.sync.failed {
            return;
        }
        let field = self.comment_field.read(cx);
        if field.is_composing() {
            return;
        }
        let body = field.text().trim().to_string();
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(id) = thread.editing else {
            return;
        };
        let pictured = thread
            .comment(id)
            .is_some_and(|comment| !comment.images.is_empty());
        if body.is_empty() && !pictured {
            return;
        }
        thread.editing = None;
        if let Some(comment) = thread.comment_mut(id) {
            comment.body.clone_from(&body);
        }
        thread.changes += 1;
        self.sync.edit_comment(id, &body);
        self.pump(cx);
        window.focus(&self.composer.focus_handle(cx), cx);
        cx.notify();
    }

    fn cancel_edit(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        if thread.editing.take().is_some() {
            self.want_link_previews(cx);
            window.focus(&self.composer.focus_handle(cx), cx);
            cx.notify();
        }
    }

    fn delete_comment(&mut self, id: u64, window: &mut Window, cx: &mut Context<Self>) {
        if self.sync.failed {
            return;
        }
        let Some(body) = self
            .thread
            .as_ref()
            .and_then(|thread| thread.comment(id))
            .map(|comment| {
                if comment.body.trim().is_empty() {
                    image_count(comment.images.len())
                } else {
                    quoted(&comment.body)
                }
            })
        else {
            return;
        };
        let answer = window.prompt(
            PromptLevel::Warning,
            "Delete this comment?",
            Some(&body),
            &["Delete", "Cancel"],
            cx,
        );
        cx.spawn_in(window, async move |this, cx| {
            if answer.await.ok() == Some(0) {
                this.update(cx, |this, cx| this.delete_confirmed(id, cx))
                    .ok();
            }
        })
        .detach();
    }

    fn delete_confirmed(&mut self, id: u64, cx: &mut Context<Self>) {
        if self.sync.failed {
            return;
        }
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(items) = thread.items.as_mut() else {
            return;
        };
        let before = items.len();
        items.retain(|item| !matches!(item, TimelineItem::Comment(comment) if comment.id == id));
        if items.len() == before {
            return;
        }
        thread.changes += 1;
        if thread.editing == Some(id) {
            thread.editing = None;
        }
        let key = thread.key.clone();
        self.sync.delete_comment(id);
        self.count_comments(&key, -1);
        self.pump(cx);
        cx.notify();
    }

    fn crumbs(&self, path: &[Key], colors: &Theme, cx: &mut Context<Self>) -> Div {
        let last = path.len().saturating_sub(1);
        div()
            .flex()
            .flex_wrap()
            .items_center()
            .gap_x(px(4.))
            .ml(px(4.))
            .mb(px(4.))
            .py(px(7.))
            .text_size(px(12.))
            .line_height(px(18.))
            .text_color(colors.muted)
            .children(path.iter().enumerate().map(|(index, key)| {
                let glyph = self
                    .outline
                    .item(key)
                    .icon
                    .as_deref()
                    .and_then(|value| todo_icon(value, 13., false, &self.icons));
                let icon_key = key.clone();
                let name_key = key.clone();
                let target = key.clone();
                let hover = colors.hover_on_bg;
                let pressed = colors.hover_strong_on_bg;
                div()
                    .flex()
                    .items_center()
                    .min_w_0()
                    .child(
                        div()
                            .id(SharedString::from(format!("crumb-link-{key}")))
                            .flex()
                            .items_center()
                            .min_w_0()
                            .px(px(3.))
                            .mx(px(-3.))
                            .rounded(px(5.))
                            .cursor_pointer()
                            .hover(move |style| style.bg(hover))
                            .active(move |style| style.bg(pressed))
                            .on_click(cx.listener(move |this, _, window, cx| {
                                let before = this.focused(cx);
                                this.jump_to(&target, before, window, cx);
                            }))
                            .children(glyph.map(|glyph| {
                                div()
                                    .debug_selector(move || format!("crumb-icon-{icon_key}"))
                                    .flex_none()
                                    .mr(px(3.))
                                    .child(glyph)
                            }))
                            .child(
                                div()
                                    .debug_selector(move || format!("crumb-{name_key}"))
                                    .min_w_0()
                                    .child(self.name_of(key)),
                            ),
                    )
                    .when(index < last, |crumb| {
                        crumb.child(div().flex_none().ml(px(4.)).child("\u{203a}"))
                    })
            }))
    }

    pub(super) fn on_open_comments(
        &mut self,
        _: &OpenComments,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if self.title_field.read(cx).is_composing() {
            return;
        }
        let Some(here) = self.focused(cx) else { return };
        self.open_comments(&here.key, window, cx);
    }

    pub(super) fn on_close_comments(
        &mut self,
        _: &CloseComments,
        _: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if self.thread.is_none() {
            cx.propagate();
            return;
        }
        if self.title_field.read(cx).is_composing() {
            return;
        }
        self.park_thread(cx);
        cx.notify();
    }

    fn on_post_comment(&mut self, _: &PostComment, _: &mut Window, cx: &mut Context<Self>) {
        self.post_comment(cx);
    }

    fn on_back_to_item(&mut self, _: &BackToItem, window: &mut Window, cx: &mut Context<Self>) {
        if self.composer.read(cx).is_composing() {
            return;
        }
        self.back_to_item(window, cx);
    }

    fn on_save_comment(&mut self, _: &SaveComment, window: &mut Window, cx: &mut Context<Self>) {
        self.save_comment(window, cx);
    }

    fn on_cancel_edit(&mut self, _: &CancelEdit, window: &mut Window, cx: &mut Context<Self>) {
        if self.comment_field.read(cx).is_composing() {
            return;
        }
        self.cancel_edit(window, cx);
    }

    fn comment_text(
        &self,
        id: &str,
        body: &str,
        font: &Font,
        readable: &mut HashMap<SharedString, Rc<Selectable>>,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let owner = SharedString::from(id.to_owned());
        let selected = self
            .thread
            .as_ref()
            .and_then(|thread| thread.selection.as_ref())
            .filter(|selection| selection.owner == owner)
            .map(Selection::range);
        let (element, text) = markdown_view(id, body, &self.query, font, &theme(cx), selected);
        readable.insert(owner.clone(), Rc::new(text));
        div()
            .relative()
            .child(element)
            .child(text_overlay(owner, cx.entity().downgrade()))
            .into_any_element()
    }

    fn press_text(
        &mut self,
        owner: &SharedString,
        event: &MouseDownEvent,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(text) = thread.readable.get(owner).cloned() else {
            return;
        };
        let offset = text.offset_for(event.position);
        let clicks = event.click_count;
        let extending = event.modifiers.shift
            && clicks <= 1
            && thread
                .selection
                .as_ref()
                .is_some_and(|selection| selection.owner == *owner);
        thread.pressed_link = None;
        if extending {
            if let Some(selection) = thread.selection.as_mut() {
                selection.extend_to(offset);
            }
        } else {
            let mut selection = Selection::press(owner.clone(), offset, clicks, &text);
            if clicks <= 1
                && let Some(href) = text.link_at(event.position)
            {
                thread.pressed_link = Some((owner.clone(), href.to_owned()));
                selection.dragging = false;
            }
            thread.selection = Some(selection);
        }
        thread.pointer = event.position;
        window.focus(&self.log_focus, cx);
        cx.notify();
    }

    fn forget_text(&mut self, owner: &SharedString, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        if thread
            .selection
            .as_ref()
            .is_some_and(|selection| selection.owner == *owner)
        {
            thread.selection = None;
            cx.notify();
        }
    }

    fn drag_text(&mut self, event: &MouseMoveEvent, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(selection) = thread
            .selection
            .as_mut()
            .filter(|selection| selection.dragging)
        else {
            return;
        };
        if event.pressed_button != Some(MouseButton::Left) {
            selection.dragging = false;
            cx.notify();
            return;
        }
        thread.pointer = event.position;
        let outside = thread.follow_pointer();
        if outside && !thread.autoscrolling {
            thread.autoscrolling = true;
            cx.spawn(async move |this, cx| {
                loop {
                    cx.background_executor().timer(AUTOSCROLL_TICK).await;
                    let going = this.update(cx, Self::autoscroll).unwrap_or(false);
                    if !going {
                        break;
                    }
                }
            })
            .detach();
        }
        cx.notify();
    }

    fn autoscroll(&mut self, cx: &mut Context<Self>) -> bool {
        let Some(thread) = self.thread.as_mut() else {
            return false;
        };
        if !thread.follow_pointer() {
            thread.autoscrolling = false;
            return false;
        }
        let viewport = thread.scroll.bounds();
        let beyond = if thread.pointer.y < viewport.top() {
            thread.pointer.y - viewport.top()
        } else {
            thread.pointer.y - viewport.bottom()
        };
        let step = (beyond.abs() / 2.).max(px(4.)).min(px(40.));
        let offset = thread.scroll.offset();
        let y = if beyond < px(0.) {
            offset.y + step
        } else {
            offset.y - step
        };
        let lowest = -thread.scroll.max_offset().y;
        thread
            .scroll
            .set_offset(point(offset.x, y.max(lowest).min(px(0.))));
        cx.notify();
        true
    }

    fn press_pane_edge(
        &mut self,
        event: &MouseDownEvent,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        cx.stop_propagation();
        self.pane_drag = Some(PaneDrag {
            x: event.position.x,
            from: pane_width(self.comments_width, window.viewport_size().width),
            moved: false,
        });
        cx.notify();
    }

    fn drag_pane_edge(&mut self, event: &MouseMoveEvent, window: &Window, cx: &mut Context<Self>) {
        let Some(drag) = self.pane_drag.as_mut() else {
            return;
        };
        if event.pressed_button != Some(MouseButton::Left) {
            self.release_pane_edge(cx);
            return;
        }
        let viewport = window.viewport_size().width;
        let to = pane_width(f32::from(drag.from + drag.x - event.position.x), viewport);
        if to == pane_width(self.comments_width, viewport) {
            return;
        }
        drag.moved = true;
        self.comments_width = f32::from(to);
        cx.notify();
    }

    fn release_pane_edge(&mut self, cx: &mut Context<Self>) {
        let Some(drag) = self.pane_drag.take() else {
            return;
        };
        if drag.moved {
            cx.emit(OutlineEvent::CommentsWidthChanged(self.comments_width));
        }
        cx.notify();
    }

    fn release_text(&mut self, position: Point<Pixels>, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        if let Some((owner, href)) = thread.pressed_link.take() {
            let released_on_it = thread
                .readable
                .get(&owner)
                .and_then(|text| text.link_at(position))
                == Some(href.as_str());
            if released_on_it && let Some(target) = link_target(&href) {
                cx.open_url(&target);
            }
            return;
        }
        if let Some(selection) = thread
            .selection
            .as_mut()
            .filter(|selection| selection.dragging)
        {
            selection.dragging = false;
            cx.notify();
        }
    }

    fn on_copy_text(&mut self, _: &Copy, _: &mut Window, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_ref() else {
            return;
        };
        let Some(selection) = thread.selection.as_ref() else {
            return;
        };
        let range = selection.range();
        let Some(text) = thread.readable.get(&selection.owner) else {
            return;
        };
        if range.is_empty() {
            return;
        }
        cx.write_to_clipboard(ClipboardItem::new_string(text.text_in(range).to_owned()));
    }

    fn on_select_all_text(&mut self, _: &SelectAll, _: &mut Window, cx: &mut Context<Self>) {
        let Some(thread) = self.thread.as_mut() else {
            return;
        };
        let Some(owner) = thread
            .selection
            .as_ref()
            .map(|selection| selection.owner.clone())
        else {
            return;
        };
        let Some(text) = thread.readable.get(&owner) else {
            return;
        };
        thread.selection = Some(Selection::whole(owner, text));
        cx.notify();
    }

    fn picture_row(
        &self,
        owner: &str,
        images: &[CommentImage],
        cx: &mut Context<Self>,
    ) -> Option<AnyElement> {
        if images.is_empty() {
            return None;
        }
        let colors = theme(cx);
        let tiles = images.iter().enumerate().map(|(index, image)| {
            let selector = format!("picture-{owner}-{index}");
            let shown = format!("{selector}-image");
            let tile = div()
                .id(SharedString::from(selector.clone()))
                .debug_selector(move || selector.clone())
                .flex()
                .flex_none()
                .h(px(THUMBNAIL))
                .max_w_full()
                .rounded(px(10.))
                .border_1()
                .border_color(colors.border)
                .bg(colors.accent_soft_on_bg);
            match self.pictures.get(&image.id).cloned() {
                Some(picture) => tile
                    .w(px(picture.thumbnail_width()))
                    .cursor_pointer()
                    .child(
                        img(picture.image.clone())
                            .debug_selector(move || shown.clone())
                            .size_full()
                            .rounded(px(10.))
                            .object_fit(ObjectFit::Cover),
                    )
                    .on_click(cx.listener(move |this, _, window, cx| {
                        this.view_picture(picture.image.clone(), window, cx);
                    }))
                    .into_any_element(),
                None => tile.w(px(THUMBNAIL)).into_any_element(),
            }
        });
        Some(
            div()
                .flex()
                .flex_wrap()
                .gap(px(6.))
                .mt(px(6.))
                .children(tiles)
                .into_any_element(),
        )
    }

    fn link_card(
        &self,
        comment: &Comment,
        sole: Option<&str>,
        font: &Font,
        cx: &mut Context<Self>,
    ) -> Option<AnyElement> {
        let key = (comment.id, comment.body.clone());
        let found = self.link_previews.get(&key);
        let preview = found.and_then(Option::as_ref);
        let url = preview
            .map(|preview| preview.url.clone())
            .or_else(|| sole.map(str::to_owned))?;
        let target = link_target(&url)?;
        let loading = found.is_none() && self.asked_link_previews.contains(&key);
        let colors = theme(cx);
        let id = comment.id;
        let host = link_label(&url);
        let title = preview.and_then(|preview| preview.title.clone());
        let detail = if loading || title.is_some() {
            Some(host.clone())
        } else {
            link_path(&url).map(str::to_owned)
        };
        let picture = match preview.and_then(|preview| preview.image.as_ref()) {
            Some(url) => {
                let frame = div()
                    .debug_selector(move || format!("link-card-{id}-picture"))
                    .flex_none()
                    .w(px(CARD_PICTURE_WIDTH))
                    .h(px(CARD_PICTURE_HEIGHT))
                    .rounded(px(6.))
                    .bg(colors.accent_soft);
                match self.link_pictures.get(url) {
                    Some(image) => frame.child(
                        img(image.clone())
                            .debug_selector(move || format!("link-card-{id}-image"))
                            .size_full()
                            .rounded(px(6.))
                            .object_fit(ObjectFit::Cover),
                    ),
                    None => frame,
                }
            }
            None => div()
                .debug_selector(move || format!("link-card-{id}-tile"))
                .flex()
                .flex_none()
                .items_center()
                .justify_center()
                .size(px(CARD_TILE))
                .rounded(px(8.))
                .bg(colors.accent_soft)
                .child(icon(Icon::Chain, 16., colors.accent)),
        };
        let heading = if loading {
            div()
                .debug_selector(move || format!("link-card-{id}-placeholder"))
                .w(gpui::relative(0.6))
                .h(px(10.))
                .my(px(4.))
                .rounded(px(5.))
                .bg(colors.border)
        } else {
            let title = title.unwrap_or_else(|| host.clone());
            let runs = vec![TextRun {
                len: title.len(),
                font: Font {
                    weight: FontWeight::SEMIBOLD,
                    ..font.clone()
                },
                color: colors.text,
                background_color: None,
                underline: None,
                strikethrough: None,
            }];
            div()
                .debug_selector(move || format!("link-card-{id}-title"))
                .text_size(px(14.))
                .line_height(px(20.))
                .child(ClampedText::new(
                    title.into(),
                    runs,
                    Some(2),
                    colors.text,
                    TextHits::default(),
                ))
        };
        Some(
            div()
                .id(SharedString::from(format!("link-card-{id}")))
                .debug_selector(move || format!("link-card-{id}"))
                .flex()
                .items_center()
                .gap(px(10.))
                .mt(px(6.))
                .px(px(10.))
                .py(px(8.))
                .border_1()
                .border_color(colors.border)
                .rounded(px(10.))
                .bg(colors.surface)
                .text_color(colors.text)
                .cursor_pointer()
                .hover(move |style| style.bg(colors.hover))
                .child(picture)
                .child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .flex()
                        .flex_col()
                        .gap(px(2.))
                        .child(heading)
                        .children(detail.map(|detail| {
                            div()
                                .debug_selector(move || format!("link-card-{id}-host"))
                                .truncate()
                                .text_size(px(12.))
                                .line_height(px(16.))
                                .text_color(colors.muted)
                                .child(detail)
                        })),
                )
                .child(icon(Icon::Link, 16., colors.muted))
                .on_click(move |_, _, cx| cx.open_url(&target))
                .into_any_element(),
        )
    }

    fn attachment_strip(attachments: &[Attachment], cx: &mut Context<Self>) -> Div {
        let colors = theme(cx);
        div()
            .flex()
            .flex_wrap()
            .gap(px(8.))
            .children(attachments.iter().enumerate().map(|(index, attachment)| {
                let ticket = attachment.ticket;
                let uploading = attachment.image.is_none();
                div()
                    .debug_selector(move || format!("attachment-{index}"))
                    .relative()
                    .flex_none()
                    .size(px(ATTACHMENT))
                    .rounded(px(10.))
                    .border_1()
                    .border_color(colors.border)
                    .bg(colors.accent_soft)
                    .children(attachment.preview.clone().map(|preview| {
                        img(preview)
                            .size_full()
                            .rounded(px(10.))
                            .object_fit(ObjectFit::Cover)
                            .when(uploading, |preview| preview.opacity(0.4))
                    }))
                    .child(
                        div()
                            .id(SharedString::from(format!("remove-attachment-{ticket}")))
                            .debug_selector(move || format!("remove-attachment-{index}"))
                            .absolute()
                            .top(px(3.))
                            .right(px(3.))
                            .size(px(20.))
                            .flex()
                            .items_center()
                            .justify_center()
                            .rounded_full()
                            .bg(hsla(0., 0., 0., 0.6))
                            .cursor_pointer()
                            .tooltip(Tooltip::text("Remove"))
                            .on_mouse_down(MouseButton::Left, |_, window, _| {
                                window.prevent_default();
                            })
                            .on_click(cx.listener(move |this, _, _, cx| this.detach(ticket, cx)))
                            .child(icon(Icon::Close, 12., white())),
                    )
            }))
    }

    pub(super) fn render_viewer(
        &mut self,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Option<AnyElement> {
        let picture = self.viewing.clone()?;
        let viewport = window.viewport_size();
        Some(
            deferred(
                anchored().position(Point::default()).child(
                    div()
                        .id("picture-view")
                        .debug_selector(|| "picture-view".into())
                        .key_context("ImageView")
                        .track_focus(&self.picture_focus)
                        .on_action(cx.listener(Self::on_close_image))
                        .occlude()
                        .w(viewport.width)
                        .h(viewport.height)
                        .p(px(16.))
                        .bg(hsla(0., 0., 0.03, 0.85))
                        .on_mouse_down(
                            MouseButton::Left,
                            cx.listener(|this, _, window, cx| this.close_picture(window, cx)),
                        )
                        .child(img(picture).size_full().object_fit(ObjectFit::Contain)),
                ),
            )
            .with_priority(2)
            .into_any_element(),
        )
    }

    fn render_event(kind: EventKind, time: &str, rail: Option<Div>, colors: &Theme) -> AnyElement {
        let (background, glyph, color) = match kind {
            EventKind::Created => (colors.accent_soft_on_bg, Icon::Add, colors.accent),
            EventKind::Completed => (colors.accent, Icon::Tick, colors.on_accent),
            EventKind::Reopened => (colors.bg, Icon::Reopen, colors.accent),
        };
        div()
            .relative()
            .flex()
            .items_center()
            .gap(px(12.))
            .pb(px(12.))
            .text_size(px(12.5))
            .line_height(px(20.))
            .text_color(colors.muted)
            .children(rail)
            .child(
                div()
                    .flex()
                    .flex_none()
                    .items_center()
                    .justify_center()
                    .size(px(16.))
                    .mx(px(-2.))
                    .rounded_full()
                    .bg(background)
                    .when(kind == EventKind::Reopened, |node| {
                        node.border_1().border_color(colors.guide)
                    })
                    .child(icon(glyph, 10., color)),
            )
            .child(
                div()
                    .flex()
                    .gap(px(4.))
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .text_color(colors.text)
                            .child(kind.label()),
                    )
                    .child("\u{b7}")
                    .child(time.to_string()),
            )
            .into_any_element()
    }

    fn render_comment(
        &self,
        comment: &Comment,
        time: &str,
        rail: Option<Div>,
        font: &Font,
        readable: &mut HashMap<SharedString, Rc<Selectable>>,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let colors = theme(cx);
        let id = comment.id;
        let editable = !self.sync.failed;
        let editing = self
            .thread
            .as_ref()
            .is_some_and(|thread| thread.editing == Some(id));
        let group: SharedString = format!("comment-{id}").into();
        let mcp = comment.via == Via::Mcp;
        let marker = if mcp {
            div()
                .flex()
                .flex_none()
                .items_center()
                .justify_center()
                .size(px(20.))
                .mx(px(-4.))
                .rounded_full()
                .bg(colors.bg)
                .border_1()
                .border_color(colors.node)
                .child(icon(Icon::Bot, 12., colors.accent))
        } else {
            dot(&colors)
        };
        let actions = (editable && !editing).then(|| {
            div()
                .absolute()
                .top(px(-6.))
                .right(px(-4.))
                .flex()
                .gap(px(2.))
                .p(px(2.))
                .border_1()
                .border_color(colors.border)
                .rounded(px(10.))
                .bg(colors.surface)
                .shadow(shadow(&colors, false))
                .occlude()
                .opacity(0.)
                .group_hover(group.clone(), |style| style.opacity(1.))
                .child(
                    icon_button(
                        SharedString::from(format!("edit-comment-{id}")),
                        Icon::Edit,
                        15.,
                        colors.hover,
                        cx,
                    )
                    .debug_selector(move || format!("edit-comment-{id}"))
                    .size(px(28.))
                    .rounded(px(8.))
                    .tooltip(Tooltip::text("Edit"))
                    .on_click(cx.listener(move |this, _, window, cx| {
                        this.start_edit(id, window, cx);
                    })),
                )
                .child(
                    icon_button(
                        SharedString::from(format!("delete-comment-{id}")),
                        Icon::Trash,
                        15.,
                        colors.hover,
                        cx,
                    )
                    .debug_selector(move || format!("delete-comment-{id}"))
                    .size(px(28.))
                    .rounded(px(8.))
                    .tooltip(Tooltip::text("Delete"))
                    .on_click(cx.listener(move |this, _, window, cx| {
                        this.delete_comment(id, window, cx);
                    })),
                )
        });
        let meta = div()
            .flex()
            .items_center()
            .gap(px(6.))
            .mb(px(2.))
            .text_size(px(12.))
            .line_height(px(20.))
            .text_color(colors.muted)
            .when(mcp, |meta| {
                meta.child(
                    div()
                        .debug_selector(move || format!("via-mcp-{id}"))
                        .font_weight(FontWeight::SEMIBOLD)
                        .text_color(colors.accent)
                        .child("via MCP"),
                )
                .child("\u{b7}")
            })
            .child(time.to_string())
            .when(comment.edited_at.is_some(), |meta| meta.child("(edited)"));
        let sole = sole_link_of(&comment.body);
        let body = if editing {
            let can_save =
                !self.comment_field.read(cx).text().trim().is_empty() || !comment.images.is_empty();
            let field = self.comment_field.clone();
            div()
                .flex()
                .flex_col()
                .gap(px(8.))
                .mt(px(2.))
                .child(
                    div()
                        .debug_selector(|| "comment-editor".into())
                        .px(px(12.))
                        .py(px(10.))
                        .border_1()
                        .border_color(colors.accent)
                        .rounded(px(12.))
                        .bg(colors.surface)
                        .min_h(px(66.))
                        .text_size(px(14.5))
                        .line_height(px(22.))
                        .text_color(colors.text)
                        .cursor_text()
                        .on_mouse_down(MouseButton::Left, move |_, window, cx| {
                            window.focus(&field.focus_handle(cx), cx);
                            window.prevent_default();
                        })
                        .child(self.comment_field.clone()),
                )
                .child(
                    div()
                        .flex()
                        .justify_end()
                        .items_center()
                        .gap(px(8.))
                        .child(
                            text_button("cancel-comment-edit", "Cancel", false, true, &colors)
                                .on_click(cx.listener(|this, _, window, cx| {
                                    this.cancel_edit(window, cx);
                                })),
                        )
                        .child(pill("save-comment", "Save", can_save, &colors).when(
                            can_save,
                            |pill| {
                                pill.on_click(cx.listener(|this, _, window, cx| {
                                    this.save_comment(window, cx);
                                }))
                            },
                        )),
                )
                .into_any_element()
        } else if let Some(sole) = sole.as_deref() {
            self.link_card(comment, Some(sole), font, cx)
                .unwrap_or_else(|| div().into_any_element())
        } else if comment.body.trim().is_empty() {
            div().into_any_element()
        } else {
            let text = self.comment_text(
                &format!("comment-text-{id}"),
                &comment.body,
                font,
                readable,
                cx,
            );
            if mcp {
                div()
                    .mt(px(2.))
                    .px(px(12.))
                    .py(px(10.))
                    .rounded(px(10.))
                    .bg(colors.hover_on_bg)
                    .child(text)
                    .into_any_element()
            } else {
                text
            }
        };
        let card = if editing || sole.is_some() {
            None
        } else {
            self.link_card(comment, None, font, cx)
        };
        let pictures = self.picture_row(&format!("comment-{id}"), &comment.images, cx);
        div()
            .id(SharedString::from(format!("comment-{id}")))
            .group(group)
            .relative()
            .flex()
            .gap(px(12.))
            .pb(px(12.))
            .children(rail)
            .child(marker)
            .child(
                div()
                    .relative()
                    .flex_1()
                    .min_w_0()
                    .flex()
                    .flex_col()
                    .child(meta)
                    .child(body)
                    .children(card)
                    .children(pictures)
                    .children(actions),
            )
            .into_any_element()
    }

    fn render_pending(
        &self,
        (ticket, body, images): (u64, &str, &[CommentImage]),
        rail: Option<Div>,
        font: &Font,
        readable: &mut HashMap<SharedString, Rc<Selectable>>,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let colors = theme(cx);
        let text = (!body.trim().is_empty()).then(|| {
            self.comment_text(&format!("pending-text-{ticket}"), body, font, readable, cx)
        });
        let pictures = self.picture_row(&format!("pending-{ticket}"), images, cx);
        div()
            .id(SharedString::from(format!("pending-{ticket}")))
            .relative()
            .flex()
            .gap(px(12.))
            .pb(px(12.))
            .opacity(0.6)
            .children(rail)
            .child(dot(&colors))
            .child(
                div()
                    .flex_1()
                    .min_w_0()
                    .flex()
                    .flex_col()
                    .child(
                        div()
                            .mb(px(2.))
                            .text_size(px(12.))
                            .line_height(px(20.))
                            .text_color(colors.muted)
                            .child("Sending\u{2026}"),
                    )
                    .children(text)
                    .children(pictures),
            )
            .into_any_element()
    }

    pub(super) fn render_thread(
        &mut self,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Option<AnyElement> {
        let colors = theme(cx);
        let thread = self.thread.as_mut()?;
        let item = self.outline.get(&thread.key)?.clone();
        let key = thread.key.clone();
        let entries = thread.entries();
        if thread.shown_entries != entries.len() {
            thread.shown_entries = entries.len();
            thread.scroll.scroll_to_bottom();
        }
        let scroll = thread.scroll.clone();
        let attachments = thread.attachments.clone();
        let problem = thread.problem.clone();
        let loaded = thread.items.is_some();
        let load_failed = thread.load_failed && !loaded;
        let editable = !self.sync.failed;
        let font = window.text_style().font();
        let path = ancestors(&self.outline, &key);
        let title = if item.title.is_empty() {
            "Untitled".to_owned()
        } else {
            item.title.clone()
        };
        let done = item.done;
        let written = entries.iter().any(Entry::is_written);

        let check = div()
            .id("thread-check")
            .debug_selector(|| "thread-check".into())
            .flex()
            .flex_none()
            .items_center()
            .justify_center()
            .size(px(28.))
            .rounded(px(8.))
            .tooltip(Tooltip::text(if done { "Reopen" } else { "Mark done" }))
            .on_mouse_down(MouseButton::Left, |_, window, _| {
                window.prevent_default();
            })
            .when(editable, |button| {
                button
                    .cursor_pointer()
                    .hover(move |style| style.bg(colors.hover_strong_on_bg))
                    .on_click(cx.listener(|this, _, window, cx| this.check_todo(window, cx)))
            })
            .when(!editable, |button| button.opacity(0.4))
            .child(if done {
                icon(Icon::Completed, 18., colors.accent)
            } else {
                icon(Icon::Done, 18., colors.muted)
            });
        let header = div()
            .flex()
            .items_start()
            .gap(px(8.))
            .pt(px(10.))
            .pr(px(10.))
            .pb(px(14.))
            .pl(px(16.))
            .border_b_1()
            .border_color(colors.border)
            .child(
                div()
                    .flex_1()
                    .min_w_0()
                    .flex()
                    .flex_col()
                    .when(!path.is_empty(), |heading| {
                        heading.child(self.crumbs(&path, &colors, cx))
                    })
                    .child(
                        div().flex().items_start().gap(px(8.)).child(check).child(
                            div()
                                .debug_selector(|| "thread-title".into())
                                .flex_1()
                                .min_w_0()
                                .pt(px(2.))
                                .text_size(px(17.))
                                .line_height(px(24.))
                                .font_weight(FontWeight::SEMIBOLD)
                                .when(done, |title| title.text_color(colors.muted).line_through())
                                .child(title),
                        ),
                    ),
            )
            .child(
                icon_button("close-comments", Icon::Close, 18., colors.hover_on_bg, cx)
                    .debug_selector(|| "close-comments".into())
                    .rounded(px(8.))
                    .tooltip(Tooltip::text("Close (Esc)"))
                    .on_click(cx.listener(|this, _, window, cx| this.close_comments(window, cx))),
            );

        let mut log: Vec<AnyElement> = Vec::new();
        let mut readable = HashMap::new();
        if load_failed {
            log.push(
                div()
                    .flex()
                    .flex_wrap()
                    .items_center()
                    .gap(px(8.))
                    .ml(px(24.))
                    .mt(px(10.))
                    .text_size(px(13.))
                    .text_color(colors.muted)
                    .child("Couldn\u{2019}t load the comments.")
                    .child(
                        text_button("retry-comments", "Try again", false, true, &colors)
                            .debug_selector(|| "retry-comments".into())
                            .on_click(cx.listener(|this, _, _, cx| this.fetch_thread(cx))),
                    )
                    .into_any_element(),
            );
        }
        for (shown_days, day) in by_day(&entries, Utc::now(), &Local).into_iter().enumerate() {
            let mut shown: Vec<AnyElement> = vec![
                div()
                    .mt(px(if shown_days == 0 { 16. } else { 8. }))
                    .mb(px(8.))
                    .text_size(px(12.))
                    .font_weight(FontWeight::SEMIBOLD)
                    .text_color(colors.muted)
                    .child(day.label)
                    .into_any_element(),
            ];
            let last = day.entries.len().saturating_sub(1);
            for (index, (entry, time)) in day.entries.iter().enumerate() {
                let rail = rail(index == 0, index == last, colors.accent_soft_on_bg);
                shown.push(match entry {
                    Entry::Logged(TimelineItem::Event { kind, .. }) => {
                        Self::render_event(*kind, time, rail, &colors)
                    }
                    Entry::Logged(TimelineItem::Comment(comment)) => {
                        self.render_comment(comment, time, rail, &font, &mut readable, cx)
                    }
                    Entry::Pending {
                        ticket,
                        body,
                        images,
                        ..
                    } => {
                        self.render_pending((*ticket, body, images), rail, &font, &mut readable, cx)
                    }
                });
            }
            log.push(div().flex().flex_col().children(shown).into_any_element());
        }
        if loaded && !written {
            log.push(
                div()
                    .ml(px(24.))
                    .mt(px(10.))
                    .text_size(px(13.))
                    .text_color(colors.muted)
                    .child("Nothing written yet. Note what you did or found.")
                    .into_any_element(),
            );
        }

        if let Some(thread) = self.thread.as_mut() {
            thread.selection = thread.selection.take().and_then(|mut selection| {
                selection.fit(readable.get(&selection.owner)?.len());
                Some(selection)
            });
            thread.readable = readable;
        }

        let composer_focused = self.composer.focus_handle(cx).is_focused(window);
        let uploading = attachments
            .iter()
            .any(|attachment| attachment.image.is_none());
        let drafted = !attachments.is_empty() || !self.composer.read(cx).text().trim().is_empty();
        let can_post = editable && !uploading && drafted;
        let can_add = editable && attachments.len() < MAX_COMMENT_IMAGES;
        let composer = self.composer.clone();
        let accent = colors.accent;
        let compose = div()
            .id("compose")
            .debug_selector(|| "compose".into())
            .flex()
            .flex_col()
            .gap(px(8.))
            .px(px(16.))
            .pt(px(12.))
            .pb(px(16.))
            .drag_over::<ExternalPaths>(move |style, _, _, _| style.bg(accent.opacity(0.08)))
            .on_drag_move(
                cx.listener(|this, event: &DragMoveEvent<ExternalPaths>, _, cx| {
                    this.follow_drop(event, cx);
                }),
            )
            .child(
                div()
                    .debug_selector(|| "compose-box".into())
                    .flex()
                    .flex_col()
                    .border_1()
                    .border_color(if composer_focused {
                        colors.accent
                    } else {
                        colors.border
                    })
                    .rounded(px(12.))
                    .bg(colors.surface)
                    .when(!attachments.is_empty(), |compose| {
                        compose.child(
                            div()
                                .px(px(10.))
                                .pt(px(10.))
                                .child(Self::attachment_strip(&attachments, cx)),
                        )
                    })
                    .child(
                        div()
                            .debug_selector(|| "composer".into())
                            .px(px(12.))
                            .pt(px(10.))
                            .pb(px(4.))
                            .min_h(px(58.))
                            .text_size(px(14.5))
                            .line_height(px(22.))
                            .text_color(colors.text)
                            .cursor_text()
                            .on_mouse_down(MouseButton::Left, move |_, window, cx| {
                                window.focus(&composer.focus_handle(cx), cx);
                                window.prevent_default();
                            })
                            .child(self.composer.clone()),
                    )
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap(px(6.))
                            .px(px(6.))
                            .pt(px(4.))
                            .pb(px(6.))
                            .child(
                                icon_button("add-pictures", Icon::Image, 18., colors.hover, cx)
                                    .debug_selector(|| "add-pictures".into())
                                    .rounded(px(8.))
                                    .tooltip(Tooltip::text("Add images"))
                                    .on_mouse_down(MouseButton::Left, |_, window, _| {
                                        window.prevent_default();
                                    })
                                    .when(!can_add, |button| button.opacity(0.4))
                                    .when(can_add, |button| {
                                        button.on_click(cx.listener(|this, _, window, cx| {
                                            this.choose_pictures(window, cx);
                                        }))
                                    }),
                            )
                            .child(div().flex_1())
                            .child(
                                pill("post-comment", "Post", can_post, &colors)
                                    .rounded(px(8.))
                                    .tooltip(Tooltip::text("Post (Enter)"))
                                    .when(can_post, |pill| {
                                        pill.on_click(
                                            cx.listener(|this, _, _, cx| this.post_comment(cx)),
                                        )
                                    }),
                            ),
                    ),
            )
            .when_some(problem, |compose, problem| {
                compose.child(
                    div()
                        .debug_selector(|| "compose-problem".into())
                        .text_size(px(13.))
                        .text_color(colors.danger)
                        .child(problem),
                )
            });

        let width = pane_width(self.comments_width, window.viewport_size().width);
        let resizing = self.pane_drag.is_some();
        let accent = colors.accent;
        let resizer = div()
            .id("pane-resizer")
            .debug_selector(|| "pane-resizer".into())
            .group("pane-resizer")
            .absolute()
            .top_0()
            .bottom_0()
            .left(px(-5.))
            .w(px(RESIZER_WIDTH))
            .occlude()
            .cursor_col_resize()
            .on_mouse_down(MouseButton::Left, cx.listener(Self::press_pane_edge))
            .child(
                div()
                    .absolute()
                    .top_0()
                    .bottom_0()
                    .left(px(3.))
                    .w(px(3.))
                    .when(resizing, |line| line.bg(accent))
                    .group_hover("pane-resizer", move |style| style.bg(accent)),
            );
        Some(
            div()
                .id("thread")
                .key_context("Thread")
                .debug_selector(|| "thread".into())
                .relative()
                .flex()
                .flex_col()
                .flex_none()
                .w(width)
                .h_full()
                .border_l_1()
                .border_color(colors.border)
                .bg(colors.bg)
                .on_action(cx.listener(Self::on_post_comment))
                .on_action(cx.listener(Self::on_back_to_item))
                .on_action(cx.listener(Self::on_save_comment))
                .on_action(cx.listener(Self::on_cancel_edit))
                .child(header)
                .child(
                    div()
                        .id("thread-log")
                        .debug_selector(|| "thread-log".into())
                        .key_context("ThreadLog")
                        .track_focus(&self.log_focus)
                        .on_action(cx.listener(Self::on_copy_text))
                        .on_action(cx.listener(Self::on_select_all_text))
                        .flex_1()
                        .min_h_0()
                        .overflow_y_scroll()
                        .restrict_scroll_to_axis()
                        .track_scroll(&scroll)
                        .px(px(16.))
                        .pb(px(12.))
                        .flex()
                        .flex_col()
                        .children(log),
                )
                .child(compose)
                .child(resizer)
                .child(drag_tracker(cx.entity().downgrade(), resizing))
                .into_any_element(),
        )
    }
}
