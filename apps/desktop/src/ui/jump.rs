use std::collections::HashMap;
use std::sync::Arc;
use std::time::Duration;

use chrono::{DateTime, Local, Utc};
use gpui::{
    AnyElement, Context, Div, ElementId, Entity, EventEmitter, FocusHandle, Focusable, FontWeight,
    HighlightStyle, KeyBinding, ScrollHandle, Stateful, StyledText, Subscription, Task, Window,
    actions, div, prelude::*, px,
};

use nestodo_desktop::error::Error;
use nestodo_desktop::jump::{CommentHit, Recent, by_group, excerpt};
use nestodo_desktop::outline::{Found, Key, Outline, ancestors, find_todos};
use nestodo_desktop::title::{marks, query_tokens};

use crate::ui::backend::Backend;
use crate::ui::icons::Icon;
use crate::ui::text_field::{FieldEvent, TextField};
use crate::ui::theme::theme;
use crate::ui::widgets::{icon, kbd};

actions!(jump, [JumpUp, JumpDown, JumpConfirm, JumpCancel]);

const SEARCH_DELAY: Duration = Duration::from_millis(250);
const MAX_COMMENT_HITS: usize = 5;

pub fn bindings() -> Vec<KeyBinding> {
    let c = Some("Jump");
    vec![
        KeyBinding::new("up", JumpUp, c),
        KeyBinding::new("ctrl-p", JumpUp, c),
        KeyBinding::new("down", JumpDown, c),
        KeyBinding::new("ctrl-n", JumpDown, c),
        KeyBinding::new("enter", JumpConfirm, c),
        KeyBinding::new("escape", JumpCancel, c),
    ]
}

pub enum JumpEvent {
    Picked(Key),
    Dismissed,
    RecentLoaded(Vec<Recent>),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Choice {
    pub(crate) key: Key,
    pub(crate) title: String,
    pub(crate) path: String,
    pub(crate) done: bool,
    pub(crate) said: Option<String>,
    pub(crate) by_claude: bool,
    pub(crate) excerpt: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Section {
    pub(crate) label: &'static str,
    pub(crate) choices: Vec<Choice>,
}

pub struct JumpDialog {
    backend: Arc<dyn Backend>,
    outline: Outline,
    keys: HashMap<u64, Key>,
    recent: Vec<Recent>,
    recent_failed: bool,
    only_open: bool,
    query: String,
    found: Vec<Found>,
    comments: Option<(String, Result<Vec<CommentHit>, Error>)>,
    sections: Vec<Section>,
    field: Entity<TextField>,
    active: usize,
    scroll: ScrollHandle,
    searching: Option<Task<()>>,
    now: fn() -> DateTime<Utc>,
    _subscription: Subscription,
}

impl EventEmitter<JumpEvent> for JumpDialog {}

impl Focusable for JumpDialog {
    fn focus_handle(&self, cx: &gpui::App) -> FocusHandle {
        self.field.focus_handle(cx)
    }
}

fn hint(keys: &[&'static str], words: &'static str, cx: &gpui::App) -> Div {
    div()
        .flex()
        .items_center()
        .gap(px(4.))
        .children(keys.iter().map(|key| kbd(*key, cx)))
        .child(words)
}

fn named(title: &str) -> &str {
    if title.is_empty() { "Untitled" } else { title }
}

impl JumpDialog {
    pub fn new(
        backend: Arc<dyn Backend>,
        outline: Outline,
        keys: HashMap<u64, Key>,
        recent: Vec<Recent>,
        now: fn() -> DateTime<Utc>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Self {
        let field = cx.new(|cx| TextField::new("Jump", cx).placeholder("Jump to a todo\u{2026}"));
        let subscription =
            cx.subscribe(&field, |this: &mut Self, field, event: &FieldEvent, cx| {
                if let FieldEvent::Changed { .. } = event {
                    let query = field.read(cx).text().trim().to_string();
                    if query != this.query {
                        this.query = query;
                        this.active = 0;
                        this.scroll.scroll_to_item(0);
                        this.found = this.find();
                        this.search_comments(cx);
                        this.rebuild();
                    }
                    cx.notify();
                }
            });
        window.focus(&field.focus_handle(cx), cx);
        let mut dialog = Self {
            backend,
            outline,
            keys,
            recent,
            recent_failed: false,
            only_open: false,
            query: String::new(),
            found: Vec::new(),
            comments: None,
            sections: Vec::new(),
            field,
            active: 0,
            scroll: ScrollHandle::new(),
            searching: None,
            now,
            _subscription: subscription,
        };
        dialog.rebuild();
        dialog.load_recent(cx);
        dialog
    }

    #[cfg(test)]
    pub fn sections(&self) -> &[Section] {
        &self.sections
    }

    #[cfg(test)]
    pub fn active(&self) -> usize {
        self.active
    }

    #[cfg(test)]
    pub fn recent_failed(&self) -> bool {
        self.recent_failed
    }

    fn answered(&self) -> Option<&Result<Vec<CommentHit>, Error>> {
        self.comments
            .as_ref()
            .filter(|(query, _)| !self.query.is_empty() && *query == self.query)
            .map(|(_, found)| found)
    }

    pub(crate) fn no_matches(&self) -> bool {
        self.sections.is_empty() && self.answered().is_some_and(Result::is_ok)
    }

    pub(crate) fn comments_failed(&self) -> bool {
        self.answered().is_some_and(Result::is_err)
    }

    fn load_recent(&mut self, cx: &mut Context<Self>) {
        let backend = self.backend.clone();
        cx.spawn(async move |this, cx| {
            let loaded = cx.background_spawn(async move { backend.recent() }).await;
            this.update(cx, |this, cx| this.recent_loaded(loaded, cx))
                .ok();
        })
        .detach();
    }

    fn recent_loaded(&mut self, loaded: Result<Vec<Recent>, Error>, cx: &mut Context<Self>) {
        match loaded {
            Ok(recent) => {
                self.recent_failed = false;
                self.recent.clone_from(&recent);
                self.found = self.find();
                cx.emit(JumpEvent::RecentLoaded(recent));
            }
            Err(_) => self.recent_failed = true,
        }
        self.rebuild();
        cx.notify();
    }

    fn search_comments(&mut self, cx: &mut Context<Self>) {
        self.comments = None;
        if self.query.is_empty() {
            self.searching = None;
            return;
        }
        let query = self.query.clone();
        let backend = self.backend.clone();
        self.searching = Some(cx.spawn(async move |this, cx| {
            cx.background_executor().timer(SEARCH_DELAY).await;
            let asked = query.clone();
            let found = cx
                .background_spawn(async move { backend.search_comments(&asked) })
                .await;
            this.update(cx, |this, cx| {
                if this.query == query {
                    this.comments = Some((query, found));
                    this.rebuild();
                    cx.notify();
                }
            })
            .ok();
        }));
    }

    fn key_of(&self, id: u64) -> Option<&Key> {
        self.keys.get(&id).filter(|key| self.outline.contains(key))
    }

    fn find(&self) -> Vec<Found> {
        let rank: HashMap<Key, usize> = self
            .recent
            .iter()
            .enumerate()
            .rev()
            .filter_map(|(at, item)| Some((self.key_of(item.id)?.clone(), at)))
            .collect();
        find_todos(&self.outline, &self.query, &rank)
    }

    fn choice(&self, key: &Key, path: &[String]) -> Choice {
        let item = self.outline.item(key);
        Choice {
            key: key.clone(),
            title: named(&item.title).to_owned(),
            path: path
                .iter()
                .map(|title| named(title))
                .collect::<Vec<_>>()
                .join(" \u{203a} "),
            done: item.done,
            said: None,
            by_claude: false,
            excerpt: None,
        }
    }

    fn located(&self, key: &Key) -> Choice {
        let path: Vec<String> = ancestors(&self.outline, key)
            .iter()
            .map(|ancestor| self.outline.item(ancestor).title.clone())
            .collect();
        self.choice(key, &path)
    }

    fn rebuild(&mut self) {
        let now = (self.now)();
        self.sections = if self.query.is_empty() {
            self.recent_sections(now)
        } else {
            self.search_sections(now)
        };
        self.active = self.active.min(self.count().saturating_sub(1));
    }

    fn recent_sections(&self, now: DateTime<Utc>) -> Vec<Section> {
        let shown = self.recent.iter().filter(|item| {
            self.key_of(item.id)
                .is_some_and(|key| !(self.only_open && self.outline.item(key).done))
        });
        by_group(shown, now, &Local)
            .into_iter()
            .map(|(group, items)| Section {
                label: group.label(),
                choices: items
                    .into_iter()
                    .filter_map(|item| {
                        Some(Choice {
                            said: Some(item.said(now, &Local, false)),
                            by_claude: item.by_claude(),
                            ..self.located(self.key_of(item.id)?)
                        })
                    })
                    .collect(),
            })
            .collect()
    }

    fn search_sections(&self, now: DateTime<Utc>) -> Vec<Section> {
        let mut recent_of: HashMap<&Key, &Recent> = HashMap::new();
        for item in &self.recent {
            if let Some(key) = self.key_of(item.id) {
                recent_of.entry(key).or_insert(item);
            }
        }
        let todos = self
            .found
            .iter()
            .map(|found| {
                let recent = recent_of.get(&found.key);
                Choice {
                    said: recent.map(|item| item.said(now, &Local, true)),
                    by_claude: recent.is_some_and(|item| item.by_claude()),
                    ..self.choice(&found.key, &found.path)
                }
            })
            .collect();
        let comments = self
            .answered()
            .and_then(|found| found.as_ref().ok())
            .into_iter()
            .flatten()
            .filter_map(|hit| {
                Some(Choice {
                    excerpt: Some(excerpt(&hit.comment, &self.query)),
                    ..self.located(self.key_of(hit.id)?)
                })
            })
            .take(MAX_COMMENT_HITS)
            .collect();
        [
            Section {
                label: "Todos",
                choices: todos,
            },
            Section {
                label: "Comments",
                choices: comments,
            },
        ]
        .into_iter()
        .filter(|section| !section.choices.is_empty())
        .collect()
    }

    fn count(&self) -> usize {
        self.sections
            .iter()
            .map(|section| section.choices.len())
            .sum()
    }

    fn chosen(&self) -> Option<&Choice> {
        self.sections
            .iter()
            .flat_map(|section| &section.choices)
            .nth(self.active)
    }

    fn child_of(&self, index: usize, step: isize) -> usize {
        let mut child = 0;
        let mut seen = 0;
        for section in &self.sections {
            child += 1;
            if index < seen + section.choices.len() {
                let at = child + index - seen;
                return if step < 0 && index == seen {
                    at - 1
                } else {
                    at
                };
            }
            child += section.choices.len();
            seen += section.choices.len();
        }
        0
    }

    fn step(&mut self, step: isize, cx: &mut Context<Self>) {
        let count = self.count();
        if count == 0 {
            return;
        }
        let current = self.active.min(count - 1);
        self.active = if step < 0 {
            current.saturating_sub(1)
        } else {
            (current + 1).min(count - 1)
        };
        self.scroll.scroll_to_item(self.child_of(self.active, step));
        cx.notify();
    }

    fn show_only_open(&mut self, only_open: bool, cx: &mut Context<Self>) {
        self.only_open = only_open;
        self.active = 0;
        self.scroll.scroll_to_item(0);
        self.rebuild();
        cx.notify();
    }

    fn up(&mut self, _: &JumpUp, _: &mut Window, cx: &mut Context<Self>) {
        self.step(-1, cx);
    }

    fn down(&mut self, _: &JumpDown, _: &mut Window, cx: &mut Context<Self>) {
        self.step(1, cx);
    }

    fn confirm(&mut self, _: &JumpConfirm, _: &mut Window, cx: &mut Context<Self>) {
        if self.field.read(cx).is_composing() {
            return;
        }
        if let Some(choice) = self.chosen() {
            cx.emit(JumpEvent::Picked(choice.key.clone()));
        }
    }

    fn cancel(&mut self, _: &JumpCancel, _: &mut Window, cx: &mut Context<Self>) {
        if !self.field.read(cx).is_composing() {
            cx.emit(JumpEvent::Dismissed);
        }
    }

    fn chip(
        &self,
        id: &'static str,
        text: &'static str,
        only_open: bool,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let colors = theme(cx);
        let pressed = self.only_open == only_open;
        div()
            .id(id)
            .debug_selector(move || id.into())
            .px(px(10.))
            .py(px(4.))
            .rounded(px(8.))
            .text_size(px(12.5))
            .cursor_pointer()
            .when(pressed, |chip| {
                chip.bg(colors.accent_soft)
                    .text_color(colors.accent_strong)
                    .font_weight(FontWeight::SEMIBOLD)
            })
            .when(!pressed, |chip| {
                chip.text_color(colors.muted)
                    .hover(move |style| style.bg(colors.hover))
            })
            .on_click(cx.listener(move |this, _, _, cx| this.show_only_open(only_open, cx)))
            .child(text)
    }

    fn render_choice(
        &self,
        choice: &Choice,
        index: usize,
        words: &[String],
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let colors = theme(cx);
        let highlighted = |text: &str, needles: &[String]| {
            let highlights: Vec<_> = marks(text, needles)
                .into_iter()
                .map(|range| {
                    (
                        range,
                        HighlightStyle {
                            background_color: Some(colors.matched),
                            ..Default::default()
                        },
                    )
                })
                .collect();
            StyledText::new(text.to_owned()).with_highlights(highlights)
        };
        let selected = index == self.active;
        let key = choice.key.clone();
        let marker = if choice.done {
            div()
                .flex()
                .items_center()
                .justify_center()
                .size(px(14.))
                .rounded(px(4.))
                .bg(colors.accent)
                .child(icon(Icon::Tick, 10., colors.on_accent))
        } else {
            div().size(px(7.)).rounded_full().bg(colors.accent)
        };
        div()
            .id(ElementId::Name(format!("jump-choice-{index}").into()))
            .debug_selector(move || format!("jump-choice-{index}"))
            .flex()
            .items_start()
            .gap(px(10.))
            .px(px(12.))
            .py(px(7.))
            .rounded(px(9.))
            .cursor_pointer()
            .when(selected, |row| row.bg(colors.accent_soft))
            .when(!selected, |row| {
                row.hover(move |style| style.bg(colors.hover))
            })
            .on_click(cx.listener(move |_, _, _, cx| {
                cx.emit(JumpEvent::Picked(key.clone()));
            }))
            .child(
                div()
                    .flex()
                    .flex_none()
                    .items_center()
                    .justify_center()
                    .w(px(16.))
                    .h(px(22.))
                    .child(marker),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .flex_1()
                    .min_w_0()
                    .gap(px(1.))
                    .child(
                        div()
                            .text_size(px(14.5))
                            .line_height(px(22.))
                            .text_color(if choice.done {
                                colors.muted
                            } else {
                                colors.text
                            })
                            .child(highlighted(&choice.title, words)),
                    )
                    .when(!choice.path.is_empty(), |text| {
                        text.child(
                            div()
                                .text_size(px(12.))
                                .line_height(px(17.))
                                .text_color(colors.muted)
                                .truncate()
                                .child(highlighted(&choice.path, words)),
                        )
                    })
                    .when_some(choice.excerpt.as_ref(), |text, excerpt| {
                        text.child(
                            div()
                                .mt(px(2.))
                                .text_size(px(12.5))
                                .line_height(px(18.))
                                .text_color(colors.text)
                                .child(highlighted(excerpt, std::slice::from_ref(&self.query))),
                        )
                    }),
            )
            .when_some(choice.said.as_ref(), |row, said| {
                row.child(
                    div()
                        .flex()
                        .flex_none()
                        .items_center()
                        .gap(px(4.))
                        .text_size(px(12.))
                        .line_height(px(22.))
                        .text_color(colors.muted)
                        .whitespace_nowrap()
                        .when(choice.by_claude, |meta| {
                            meta.child(icon(Icon::Bot, 14., colors.muted))
                        })
                        .child(said.clone()),
                )
            })
            .into_any_element()
    }
}

impl Render for JumpDialog {
    fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let colors = theme(cx);
        let words = query_tokens(&self.query);
        let browsing = self.query.is_empty();
        let mut children: Vec<AnyElement> = Vec::new();
        let mut index = 0;
        for section in &self.sections {
            children.push(
                div()
                    .px(px(12.))
                    .pt(px(10.))
                    .pb(px(4.))
                    .text_size(px(12.))
                    .font_weight(FontWeight::SEMIBOLD)
                    .text_color(colors.muted)
                    .child(section.label)
                    .into_any_element(),
            );
            for choice in &section.choices {
                children.push(self.render_choice(choice, index, &words, cx));
                index += 1;
            }
        }
        if self.comments_failed() {
            children.push(
                div()
                    .debug_selector(|| "comments-failed".into())
                    .px(px(12.))
                    .pt(px(10.))
                    .pb(px(4.))
                    .text_size(px(13.))
                    .text_color(colors.muted)
                    .child("Couldn\u{2019}t search comments.")
                    .into_any_element(),
            );
        }
        div()
            .key_context("Jump")
            .flex()
            .flex_col()
            .min_h_0()
            .on_action(cx.listener(Self::up))
            .on_action(cx.listener(Self::down))
            .on_action(cx.listener(Self::confirm))
            .on_action(cx.listener(Self::cancel))
            .child(
                div()
                    .flex()
                    .flex_none()
                    .items_center()
                    .gap(px(8.))
                    .h(px(42.))
                    .m(px(12.))
                    .px(px(12.))
                    .border_1()
                    .border_color(colors.accent)
                    .rounded(px(10.))
                    .bg(colors.surface)
                    .child(icon(Icon::Filter, 18., colors.muted))
                    .child(
                        div()
                            .flex_1()
                            .min_w_0()
                            .text_size(px(15.))
                            .line_height(px(20.))
                            .text_color(colors.text)
                            .child(self.field.clone()),
                    ),
            )
            .when(browsing, |dialog| {
                dialog.child(
                    div()
                        .flex()
                        .flex_none()
                        .items_center()
                        .gap(px(6.))
                        .px(px(18.))
                        .pb(px(2.))
                        .child(
                            div()
                                .flex_1()
                                .text_size(px(13.))
                                .font_weight(FontWeight::BOLD)
                                .child("Recent"),
                        )
                        .child(self.chip("show-all", "All", false, cx))
                        .child(self.chip("show-open", "Open", true, cx)),
                )
            })
            .when(browsing && self.recent_failed, |dialog| {
                dialog.child(
                    div()
                        .debug_selector(|| "recent-failed".into())
                        .flex_none()
                        .px(px(18.))
                        .pt(px(8.))
                        .text_size(px(13.))
                        .text_color(colors.muted)
                        .child("Couldn\u{2019}t load recent work."),
                )
            })
            .when(self.no_matches(), |dialog| {
                dialog.child(
                    div()
                        .flex_none()
                        .px(px(22.))
                        .pt(px(14.))
                        .pb(px(18.))
                        .text_size(px(13.))
                        .text_color(colors.muted)
                        .child("No matches."),
                )
            })
            .child(
                div()
                    .id("jump-options")
                    .flex()
                    .flex_col()
                    .min_h_0()
                    .px(px(6.))
                    .pb(px(8.))
                    .overflow_y_scroll()
                    .track_scroll(&self.scroll)
                    .children(children),
            )
            .child(
                div()
                    .flex()
                    .flex_none()
                    .flex_wrap()
                    .gap_x(px(16.))
                    .gap_y(px(6.))
                    .px(px(16.))
                    .py(px(9.))
                    .border_t_1()
                    .border_color(colors.grid)
                    .text_size(px(12.))
                    .text_color(colors.muted)
                    .child(hint(&["\u{2191}", "\u{2193}"], "to choose", cx))
                    .child(hint(&["Enter"], "to open", cx))
                    .child(hint(&["Esc"], "to close", cx)),
            )
    }
}
