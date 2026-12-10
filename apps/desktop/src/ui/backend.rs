use nestodo_desktop::api::{Client, StatsResponse};
use nestodo_desktop::error::Error;
use nestodo_desktop::icon::ImageIcon;
use nestodo_desktop::jump::{CommentHit, Recent};
use nestodo_desktop::profile::Profile;
use nestodo_desktop::thread::{CommentImage, LinkPreview, TimelineItem};
use nestodo_desktop::webhook::{Analytics, WebhookEdit, Webhooks};
use nestodo_desktop::wire::{Reply, Request, Todo};

pub trait Backend: Send + Sync + 'static {
    fn list(&self) -> Result<Vec<Todo>, Error>;
    fn request(&self, request: &Request) -> Result<Reply, Error>;
    fn timeline(&self, id: u64) -> Result<Vec<TimelineItem>, Error>;
    fn recent(&self) -> Result<Vec<Recent>, Error>;
    fn search_comments(&self, query: &str) -> Result<Vec<CommentHit>, Error>;
    fn stats(&self, time_zone: &str) -> Result<StatsResponse, Error>;
    fn webhooks(&self) -> Result<Webhooks, Error>;
    fn save_webhook(&self, edit: &WebhookEdit) -> Result<Webhooks, Error>;
    fn remove_webhook(&self) -> Result<(), Error>;
    fn analytics(&self) -> Result<Analytics, Error>;
    fn set_analytics(&self, enabled: bool) -> Result<bool, Error>;
    fn profile(&self) -> Result<Profile, Error>;
    fn save_name(&self, name: &str) -> Result<Profile, Error>;
    fn save_avatar(&self, image: &[u8]) -> Result<Profile, Error>;
    fn remove_avatar(&self) -> Result<(), Error>;
    fn avatar(&self, url: &str) -> Result<Vec<u8>, Error>;
    fn icons(&self) -> Result<Vec<ImageIcon>, Error>;
    fn add_icon(&self, name: &str, image: &[u8]) -> Result<ImageIcon, Error>;
    fn rename_icon(&self, id: &str, name: &str) -> Result<ImageIcon, Error>;
    fn delete_icon(&self, id: &str) -> Result<(), Error>;
    fn icon_image(&self, url: &str) -> Result<Vec<u8>, Error>;
    fn add_comment_image(&self, image: &[u8]) -> Result<CommentImage, Error>;
    fn comment_image(&self, url: &str) -> Result<Vec<u8>, Error>;
    fn link_preview(&self, comment: u64) -> Result<Option<LinkPreview>, Error>;
    fn link_preview_image(&self, url: &str) -> Result<Vec<u8>, Error>;
}

impl Backend for Client {
    fn list(&self) -> Result<Vec<Todo>, Error> {
        Client::list(self)
    }

    fn request(&self, request: &Request) -> Result<Reply, Error> {
        Client::request(self, request)
    }

    fn timeline(&self, id: u64) -> Result<Vec<TimelineItem>, Error> {
        Client::timeline(self, id)
    }

    fn recent(&self) -> Result<Vec<Recent>, Error> {
        Client::recent(self)
    }

    fn search_comments(&self, query: &str) -> Result<Vec<CommentHit>, Error> {
        Client::search_comments(self, query)
    }

    fn stats(&self, time_zone: &str) -> Result<StatsResponse, Error> {
        Client::stats(self, time_zone)
    }

    fn webhooks(&self) -> Result<Webhooks, Error> {
        Client::webhooks(self)
    }

    fn save_webhook(&self, edit: &WebhookEdit) -> Result<Webhooks, Error> {
        Client::save_webhook(self, edit)
    }

    fn remove_webhook(&self) -> Result<(), Error> {
        Client::remove_webhook(self)
    }

    fn analytics(&self) -> Result<Analytics, Error> {
        Client::analytics(self)
    }

    fn set_analytics(&self, enabled: bool) -> Result<bool, Error> {
        Client::set_analytics(self, enabled)
    }

    fn profile(&self) -> Result<Profile, Error> {
        Client::profile(self)
    }

    fn save_name(&self, name: &str) -> Result<Profile, Error> {
        Client::save_name(self, name)
    }

    fn save_avatar(&self, image: &[u8]) -> Result<Profile, Error> {
        Client::save_avatar(self, image)
    }

    fn remove_avatar(&self) -> Result<(), Error> {
        Client::remove_avatar(self)
    }

    fn avatar(&self, url: &str) -> Result<Vec<u8>, Error> {
        Client::avatar(self, url)
    }

    fn icons(&self) -> Result<Vec<ImageIcon>, Error> {
        Client::icons(self)
    }

    fn add_icon(&self, name: &str, image: &[u8]) -> Result<ImageIcon, Error> {
        Client::add_icon(self, name, image)
    }

    fn rename_icon(&self, id: &str, name: &str) -> Result<ImageIcon, Error> {
        Client::rename_icon(self, id, name)
    }

    fn delete_icon(&self, id: &str) -> Result<(), Error> {
        Client::delete_icon(self, id)
    }

    fn icon_image(&self, url: &str) -> Result<Vec<u8>, Error> {
        Client::icon_image(self, url)
    }

    fn add_comment_image(&self, image: &[u8]) -> Result<CommentImage, Error> {
        Client::add_comment_image(self, image)
    }

    fn comment_image(&self, url: &str) -> Result<Vec<u8>, Error> {
        Client::comment_image(self, url)
    }

    fn link_preview(&self, comment: u64) -> Result<Option<LinkPreview>, Error> {
        Client::link_preview(self, comment)
    }

    fn link_preview_image(&self, url: &str) -> Result<Vec<u8>, Error> {
        Client::link_preview_image(self, url)
    }
}
