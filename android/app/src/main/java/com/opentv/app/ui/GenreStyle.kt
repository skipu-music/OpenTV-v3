package com.opentv.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.Museum
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.SentimentVerySatisfied
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material.icons.filled.Tv
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/** The icon and colour a genre tile is drawn with. The ids are the channel list's category ids. */
data class GenreStyle(val icon: ImageVector, val color: Color)

// colours are dark enough that white text on them stays easy to read
private val Blue = Color(0xFF2456B8)
private val Green = Color(0xFF1B7A45)
private val Rose = Color(0xFF9D2F57)
private val Violet = Color(0xFF6236B8)
private val Amber = Color(0xFF9A5A08)
private val Orange = Color(0xFFB4470A)
private val Teal = Color(0xFF0F6E78)
private val Slate = Color(0xFF48536B)

fun genreStyle(id: String): GenreStyle = when (id) {
    "news" -> GenreStyle(Icons.Filled.Public, Blue)
    "sports" -> GenreStyle(Icons.Filled.SportsSoccer, Green)
    "movies" -> GenreStyle(Icons.Filled.Movie, Rose)
    "music" -> GenreStyle(Icons.Filled.MusicNote, Violet)
    "kids" -> GenreStyle(Icons.Filled.ChildCare, Amber)
    "animation" -> GenreStyle(Icons.Filled.MovieFilter, Orange)
    "entertainment" -> GenreStyle(Icons.Filled.LiveTv, Orange)
    "series" -> GenreStyle(Icons.Filled.Theaters, Violet)
    "comedy" -> GenreStyle(Icons.Filled.SentimentVerySatisfied, Amber)
    "documentary" -> GenreStyle(Icons.Filled.Explore, Teal)
    "education" -> GenreStyle(Icons.Filled.School, Blue)
    "science" -> GenreStyle(Icons.Filled.Science, Teal)
    "business" -> GenreStyle(Icons.Filled.Business, Slate)
    "lifestyle" -> GenreStyle(Icons.Filled.Spa, Green)
    "cooking" -> GenreStyle(Icons.Filled.Restaurant, Orange)
    "travel" -> GenreStyle(Icons.Filled.Flight, Blue)
    "outdoor" -> GenreStyle(Icons.Filled.Terrain, Green)
    "religious" -> GenreStyle(Icons.Filled.MenuBook, Teal)
    "culture" -> GenreStyle(Icons.Filled.Museum, Rose)
    "classic" -> GenreStyle(Icons.Filled.History, Slate)
    "family" -> GenreStyle(Icons.Filled.FamilyRestroom, Rose)
    "relax" -> GenreStyle(Icons.Filled.SelfImprovement, Teal)
    "auto" -> GenreStyle(Icons.Filled.DirectionsCar, Slate)
    "weather" -> GenreStyle(Icons.Filled.Cloud, Blue)
    "shop" -> GenreStyle(Icons.Filled.ShoppingBag, Violet)
    "legislative" -> GenreStyle(Icons.Filled.Gavel, Slate)
    "general" -> GenreStyle(Icons.Filled.Tv, Slate)
    else -> GenreStyle(Icons.Filled.Category, Slate)
}
