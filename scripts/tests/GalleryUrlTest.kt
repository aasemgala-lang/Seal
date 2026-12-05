import com.junkfood.seal.util.GalleryPostUrl
import com.junkfood.seal.util.CarouselSelection

fun main() {
    val canonical = GalleryPostUrl::instagramPost
    val original = "https://www.instagram.com/p/DglUZ0UkSYt/?img_index=2&evlk=tracking"
    check(canonical(original) == "https://www.instagram.com/p/DglUZ0UkSYt/")
    check(CarouselSelection.requestedInstagramSlide(original) == 2)
    check(canonical("https://instagram.com/reel/abc_12-3/") == "https://www.instagram.com/reel/abc_12-3/")
    check(canonical("https://www.instagram.com/reels/abc/") == "https://www.instagram.com/reel/abc/")
    check(canonical("https://www.instagram.com.evil.example/p/abc/") == null)
    check(canonical("https://www.instagram.com@evil.example/p/abc/") == null)
    check(canonical("http://instagram.com/p/abc/") == null)
    check(canonical("https://instagram.com/stories/name/123/") == null)
    check(canonical("https://instagram.com/p/abc/extra") == null)
    check(canonical("https://instagram.com/p/a%20b/") == null)
    check(CarouselSelection.requestedInstagramSlide("https://instagram.com/p/a/?img_index=0") == null)
    println("11 URL/slide checks passed")
}
