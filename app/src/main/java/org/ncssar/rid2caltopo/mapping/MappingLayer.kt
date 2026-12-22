package org.ncssar.rid2caltopo.mapping

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.ncssar.rid2caltopo.video.mapcache.TileCacheMapProvider
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.overlay.TilesOverlay
import java.net.HttpURLConnection
import java.net.URI

data class MappingLayer(val id: String, val incidentId: String, val title: String,
    val tileUrlTemplate: String, val minZoom: Int, val maxZoom: Int,
    val bounds: List<Double> = emptyList(),val capturedAt:String="",val resolutionCmPerPixel:Double=0.0,
    val photoCount:Int=0,val profile:String="",val quality:String="",val engine:String="",val surfaceModel:String="",
    val assignmentBoundary:List<List<Double>> =emptyList(), val processedAt:String="",
    val cameraProfileId:String="", val missionId:String="",
    /** Share of the assignment's 2D surface using estimated heights; NaN for older layers or when fill was off. */
    val estimatedFillFraction:Double=Double.NaN, val fillRadiusMeters:Double=Double.NaN) {
    /** Inspector line, e.g. "Estimated (no measured depth): 12%". Null when there is no fill fraction. */
    val estimatedFillSummary: String? get() = fillSummary(estimatedFillFraction)
    val generatedInstant: java.time.Instant? get() = runCatching { java.time.Instant.parse(processedAt) }.getOrNull()
    val resultTitle: String get() = if(capturedAt.isNotBlank()) title.removeSuffix(" · $capturedAt") else title
    val generatedLabel: String get() = MappingTimestamps.generated(processedAt)

    fun json() = JSONObject().apply {
        put("type","r2c_mapping_layer");put("version",1);put("tileScheme","xyz")
        put("layerId",id);put("incidentId",incidentId);put("title",title);put("tileUrlTemplate",tileUrlTemplate)
        put("minZoom",minZoom);put("maxZoom",maxZoom)
        if (bounds.isNotEmpty()) put("bounds",JSONArray(bounds))
        put("processedAt",processedAt);put("captureTimeLocal",capturedAt);put("groundResolutionCmPerPixel",resolutionCmPerPixel)
        put("cameraProfileId",cameraProfileId);if(missionId.isNotBlank())put("missionId",missionId)
        put("photoCount",photoCount);put("profile",profile);put("quality",quality);put("engine",engine)
        if(surfaceModel.isNotBlank())put("surfaceModel",JSONObject(surfaceModel))
        if(assignmentBoundary.isNotEmpty())put("assignmentBoundary",JSONArray(assignmentBoundary))
        if(estimatedFillFraction.isFinite())put("estimatedFillFraction",estimatedFillFraction)
        if(fillRadiusMeters.isFinite())put("fillRadiusMeters",fillRadiusMeters)
    }
    fun overlay(context: Context,onInvalidate:()->Unit={}): Pair<TileCacheMapProvider,TilesOverlay> {
        val source = tileSource()
        val uri=URI(tileUrlTemplate.replace("{Z}","0").replace("{X}","0").replace("{Y}","0"))
        val localOnly=uri.host in listOf("127.0.0.1","localhost","::1","[::1]")
        val provider = MappingTileProvider(context,source,networkAllowed=!localOnly,bounds=bounds)
        val boundary=if(MappingBoundary.soft(context,id))MappingBoundary.resolve(context.filesDir,this) else null
        return provider to (if(boundary!=null)MappingBoundaryOverlay(provider,context,boundary,onInvalidate) else TilesOverlay(provider,context)).apply {
            setLoadingBackgroundColor(android.graphics.Color.TRANSPARENT)
            setLoadingLineColor(android.graphics.Color.TRANSPARENT)
        }
    }
    fun tileSource(): XYTileSource = object : XYTileSource("R2C-Mapping-$id",minZoom,maxZoom,256,".png",emptyArray()) {
            override fun getTileURLString(index: Long): String = tileUrlTemplate.replace("{Z}",MapTileIndex.getZoom(index).toString())
                .replace("{X}",MapTileIndex.getX(index).toString()).replace("{Y}",MapTileIndex.getY(index).toString())
        }
    fun displayBounds(context:Context):List<Double> {
        val boundary=if(MappingBoundary.soft(context,id))MappingBoundary.resolve(context.filesDir,this) else null
        if(boundary==null)return bounds
        val xs=boundary.coordinates.map{MappingGeometry.east(it[0])};val ys=boundary.coordinates.map{MappingGeometry.north(it[1])}
        val margin=MappingBoundary.FEATHER_METERS/boundary.scale
        return listOf(MappingGeometry.longitude(xs.min()-margin),MappingGeometry.latitude(ys.min()-margin),
            MappingGeometry.longitude(xs.max()+margin),MappingGeometry.latitude(ys.max()+margin))
    }
    companion object {
        private fun savedLayers(context:Context):List<MappingLayer> = context.getSharedPreferences("mapping_layers",0).all
            .filterKeys{!it.startsWith("hidden:")&&!it.startsWith("selected")}.values.filterIsInstance<String>().flatMap{text->
                runCatching{val array=JSONArray(text);(0 until array.length()).map{parse(array.getJSONObject(it))}}.getOrDefault(emptyList())
            }.distinctBy{it.id}
        /** Cheap shallow tile probe: layer.json plus one zoom/x tile png. Not a DFS. */
        fun hasTileManifest(directory:java.io.File):Boolean {
            if(!java.io.File(directory,"layer.json").isFile)return false
            val zooms=directory.listFiles()?.filter{it.isDirectory&&it.name.toIntOrNull()!=null}.orEmpty()
            for(z in zooms){
                val xs=z.listFiles()?.filter{it.isDirectory}.orEmpty()
                for(x in xs){
                    if(x.listFiles()?.any{it.isFile&&it.extension.equals("png",true)}==true)return true
                }
            }
            return false
        }
        fun hasTileManifest(context:Context,id:String):Boolean =
            hasTileManifest(LocalMappingTiles.directory(context,id))
        fun allLocal(context:Context):List<MappingLayer> = savedLayers(context)
            .filter{hasTileManifest(context,it.id)}
        fun selectLocal(context:Context,layer:MappingLayer?):Boolean {
            val preferences=context.getSharedPreferences("mapping_layers",0)
            if(layer==null){
                preferences.edit().putString("selectedLocalLayer",null).apply()
                MappingWorkspaceState.clearLocalPreviewZoom()
                org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug("MappingLayer","Selected local layer=none")
                return true
            }
            if(savedLayers(context).none{it.id==layer.id}){
                org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn("MappingLayer","MapLayer select refused id=${layer.id.take(8)} reason=unregistered")
                return false
            }
            if(!hasTileManifest(context,layer.id)){
                org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn("MappingLayer","MapLayer select refused id=${layer.id.take(8)} reason=no-tiles")
                return false
            }
            preferences.edit().putString("selectedLocalLayer",layer.id).apply()
            // Selecting a layer shows it again after "Hide local preview" hid it (iOS sets it visible on select).
            visibility(context,layer.incidentId,layer.id,true)
            // One-shot map zoom, matching iOS localPreviewZoomToken — only explicit select zooms.
            MappingWorkspaceState.requestLocalPreviewZoom()
            org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug("MappingLayer","Selected local layer=${layer.id.take(8)}")
            return true
        }
        /**
         * "Hide local preview": clears the selected preview and hides every saved local layer, matching iOS
         * AppleLocalMappingView ("Hide local preview"). Selecting a layer again unhides it in [selectLocal].
         * Reads and writes preferences: call on Dispatchers.IO.
         */
        fun hideLocalPreview(context:Context) {
            selectLocal(context,null)
            for(layer in savedLayers(context)) visibility(context,layer.incidentId,layer.id,false)
        }
        fun selectedLocal(context:Context):MappingLayer? {
            val preferences=context.getSharedPreferences("mapping_layers",0)
            val id=PreferenceTypeSafety.string(preferences,"selectedLocalLayer")?:return null
            val layer=savedLayers(context).firstOrNull{it.id==id}
            if(layer==null||!hasTileManifest(context,id)){
                preferences.edit().remove("selectedLocalLayer").apply()
                org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn("MappingLayer","MapLayer sel stale id=${id.take(8)} cleared")
                return null
            }
            return layer
        }
        fun fillSummary(fraction:Double):String? {
            if(!fraction.isFinite()||fraction<0)return null
            val percent=fraction*100
            return "Estimated (no measured depth): "+(if(percent>0&&percent<1)"<1%" else "${Math.round(percent)}%")
        }
        fun parse(value: JSONObject) = MappingLayer(value.getString("layerId"),value.getString("incidentId"),value.getString("title"),
            value.getString("tileUrlTemplate"),value.getInt("minZoom"),value.getInt("maxZoom"),
            value.optJSONArray("bounds")?.let { array -> (0 until array.length()).map { array.getDouble(it) } } ?: emptyList(),
            value.optString("captureTimeLocal"),value.optDouble("groundResolutionCmPerPixel",0.0),value.optInt("photoCount"),value.optString("profile"),value.optString("quality"),value.optString("engine"),value.optJSONObject("surfaceModel")?.toString().orEmpty(),
            value.optJSONArray("assignmentBoundary")?.let{MappingBoundary.parse(it)}?:emptyList(),value.optString("processedAt"),value.optString("cameraProfileId"),value.optString("missionId"),
            value.optDouble("estimatedFillFraction",Double.NaN),value.optDouble("fillRadiusMeters",Double.NaN)).also {
            java.util.UUID.fromString(it.id)
            require(it.minZoom in 0..23 && it.maxZoom in it.minZoom..23) { "Invalid layer zoom range." }
            require(it.bounds.isEmpty() || (it.bounds.size == 4 && it.bounds.all { bound -> bound.isFinite() } &&
                it.bounds[0] in -180.0..180.0 && it.bounds[2] in -180.0..180.0 &&
                it.bounds[1] in -90.0..90.0 && it.bounds[3] in -90.0..90.0 &&
                it.bounds[0] < it.bounds[2] && it.bounds[1] < it.bounds[3])) { "Invalid layer bounds." }
            require(listOf("{Z}","{X}","{Y}").all(it.tileUrlTemplate::contains)) { "Layer needs an XYZ tile URL." }
            val url = URI(it.tileUrlTemplate.replace("{Z}","0").replace("{X}","0").replace("{Y}","0"))
            require(url.scheme in listOf("http","https") && url.host != null && url.userInfo == null) { "Invalid layer tile URL." }
        }
        fun fetch(url: String, incidentId: String): MappingLayer {
            val uri = URI(url.trim())
            require(uri.scheme in listOf("http","https") && uri.host != null && uri.userInfo == null) { "Enter an HTTP(S) layer link from the mapping station." }
            val connection = uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout=10000;connection.readTimeout=20000
                require(connection.responseCode==200) { "Layer link is unavailable or expired. Get a new link from the station." }
                val bytes=connection.inputStream.use { stream ->
                    val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(65536)
                    while(output.size()<=1024*1024) { val read=stream.read(buffer);if(read<0)break;output.write(buffer,0,read) }
                    output.toByteArray()
                }
                require(bytes.size<=1024*1024) { "Layer manifest is too large." }
                val value=JSONObject(String(bytes,Charsets.UTF_8))
                require(value.optString("type")=="r2c_mapping_layer" && value.optInt("version")==1 && value.optString("tileScheme")=="xyz") { "Unsupported 2D layer." }
                val layer=parse(value)
                require(layer.incidentId==incidentId) { "This layer belongs to another incident map." }
                return layer
            } finally { connection.disconnect() }
        }
        fun load(context: Context, incidentId: String): List<MappingLayer> {
            val preferences=context.getSharedPreferences("mapping_layers",0)
            val text=PreferenceTypeSafety.string(preferences,incidentId,"[]") ?: "[]"
            val hidden=PreferenceTypeSafety.stringSet(preferences,"hidden:$incidentId")
            return runCatching { val array=JSONArray(text);(0 until array.length()).map { parse(array.getJSONObject(it)) }.filterNot { it.id in hidden } }.getOrDefault(emptyList())
        }
        fun save(context: Context, incidentId: String, layers: List<MappingLayer>) {
            val array=JSONArray();layers.forEach { array.put(it.json()) }
            context.getSharedPreferences("mapping_layers",0).edit().putString(incidentId,array.toString()).apply()
        }
        fun visibility(context: Context, incidentId: String, layerId: String, visible: Boolean) {
            val preferences=context.getSharedPreferences("mapping_layers",0)
            val hidden=PreferenceTypeSafety.stringSet(preferences,"hidden:$incidentId").toMutableSet()
            if(visible)hidden.remove(layerId) else hidden.add(layerId)
            preferences.edit().putStringSet("hidden:$incidentId",hidden).apply()
        }
        /** Metadata only. No original photos or imagery are downloaded by discovery. */
        fun refreshShared(context: Context, incidentId: String): Boolean {
            val prefix=org.ncssar.rid2caltopo.data.CaltopoClient.GetTrackerUrlPfx().trimEnd('/')
            val token=org.ncssar.rid2caltopo.data.CaltopoClient.GetTrackerApiKey()
            if(prefix.isEmpty() || token.isEmpty() || incidentId.isEmpty())return false
            val request=okhttp3.Request.Builder().url("$prefix/api/v1/mapping-layers?incidentId=${java.net.URLEncoder.encode(incidentId,"UTF-8")}")
                .header("X-SAR-Token",token).header("X-R2C-Functionality-Release",org.ncssar.rid2caltopo.BuildConfig.TRACKER_FUNCTIONALITY_RELEASE.toString()).build()
            org.ncssar.rid2caltopo.data.CaltopoSession.MyOkHttpClient.newCall(request).execute().use { response ->
                if(response.code in listOf(401,403,404,503))return false
                if(!response.isSuccessful)return true
                val body=response.body ?: return true
                val bytes=body.byteStream().use { stream ->
                    val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(65536)
                    while(output.size()<=1024*1024) { val count=stream.read(buffer);if(count<0)break;output.write(buffer,0,count) }
                    output.toByteArray()
                }
                if(bytes.size>1024*1024)return true
                val values=JSONArray(String(bytes,Charsets.UTF_8));val hidden=PreferenceTypeSafety.stringSet(context.getSharedPreferences("mapping_layers",0),"hidden:$incidentId")
                val discovered=(0 until values.length()).mapNotNull { index -> runCatching {
                    val descriptor=values.getJSONObject(index);val manifest=descriptor.getJSONObject("manifest")
                    manifest.put("tileUrlTemplate",descriptor.getString("tileUrlTemplate"));parse(manifest)
                }.getOrNull() }.filter { it.incidentId==incidentId && it.id !in hidden }
                val ids=discovered.map { it.id }.toSet()
                save(context,incidentId,load(context,incidentId).filterNot { it.id in ids }+discovered)
                return true
            }
        }
    }
}
