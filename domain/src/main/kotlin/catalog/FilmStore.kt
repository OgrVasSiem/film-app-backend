package catalog

import catalog.auth.AuthStore
import catalog.library.LibraryStore
import catalog.packs.PackStore

interface FilmStore : catalog.recommendations.SystemStore, catalog.recommendations.RecommendationsStore, AuthStore, PackStore, LibraryStore
