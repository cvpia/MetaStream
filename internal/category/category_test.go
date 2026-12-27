package category

import "testing"

func TestMoviePilotDefaultRules(t *testing.T) {
	cases := []struct {
		name string
		in   Input
		want string
	}{
		{"动画优先于华语", Input{MediaType: "movie", GenreIDs: []int{16, 18}, OriginalLanguage: "zh"}, "动画电影"},
		{"华语电影", Input{MediaType: "movie", GenreIDs: []int{18}, OriginalLanguage: "zh"}, "华语电影"},
		{"外语电影", Input{MediaType: "movie", GenreIDs: []int{28}, OriginalLanguage: "en"}, "外语电影"},
		{"国漫需要动画加中国", Input{MediaType: "tv", GenreIDs: []int{16}, CountryCodes: []string{"CN"}}, "国漫"},
		{"日番", Input{MediaType: "tv", GenreIDs: []int{16}, CountryCodes: []string{"JP"}}, "日番"},
		{"日本非动画归日韩剧", Input{MediaType: "tv", GenreIDs: []int{18}, CountryCodes: []string{"JP"}}, "日韩剧"},
		{"美国动画剧未命中前三", Input{MediaType: "tv", GenreIDs: []int{16}, CountryCodes: []string{"US"}}, "欧美剧"},
		{"纪录片", Input{MediaType: "tv", GenreIDs: []int{99}}, "纪录片"},
		{"儿童", Input{MediaType: "tv", GenreIDs: []int{10762}}, "儿童"},
		{"综艺双ID之一", Input{MediaType: "tv", GenreIDs: []int{10767}}, "综艺"},
		{"国产剧靠地区", Input{MediaType: "tv", Genres: []string{"剧情"}, Countries: []string{"中国大陆"}}, "国产剧"},
		{"欧美剧", Input{MediaType: "tv", GenreIDs: []int{18}, CountryCodes: []string{"GB"}}, "欧美剧"},
		{"未分类", Input{MediaType: "tv", GenreIDs: []int{18}, CountryCodes: []string{"BR"}}, "未分类"},
	}
	for _, tc := range cases {
		if got := Classify(tc.in); got != tc.want {
			t.Errorf("%s: got %q want %q", tc.name, got, tc.want)
		}
	}
}
