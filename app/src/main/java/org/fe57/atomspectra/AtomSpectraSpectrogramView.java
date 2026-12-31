package org.fe57.atomspectra;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.View;
import android.view.MotionEvent;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

@SuppressLint({"DefaultLocale", "DrawAllocation"})
public class AtomSpectraSpectrogramView extends View {
    public final static String SCALE_LIN = "lin";
    public final static String SCALE_SQRT = "sqrt";
    public final static String SCALE_LOG = "log";

    public final static String PALETTE_IRON = "iron";
    public final static String PALETTE_LIME = "lime";
    public final static String PALETTE_YELLOW = "yellow";
    public final static String PALETTE_GRAY = "gray";
    public final static String PALETTE_GLOW = "glow";
    public final static String PALETTE_OCEAN = "ocean";

    private static final int[] IRON_PALETTE = interpolatePalette(true,
            0xff03030b, 0xff0f0b2d, 0xff2e115f, 0xff5d1880, 0xff9f206a,
            0xffda343c, 0xfff75f18, 0xfffe9d18, 0xffffd23f, 0xfffff6a8, 0xfffffff8);
    // BecqMoni WaterfallFrame.Ramp truncates each interpolated RGB component.
    private static final int[] OCEAN_PALETTE = interpolatePalette(false,
            0xff081a34, 0xff054f7b, 0xff00b1c8, 0xff71d8a9, 0xfffce27c, 0xfff36b50);

    private static int[] interpolatePalette(boolean round, int... stops) {
        int[] colors = new int[256];
        for (int i = 0; i < colors.length; i++) {
            double position = (double) i / (colors.length - 1) * (stops.length - 1);
            int index = Math.min((int) position, stops.length - 2);
            double fraction = position - index;
            colors[i] = 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int a = (stops[index] >> shift) & 255;
                int b = (stops[index + 1] >> shift) & 255;
                double component = a + (b - a) * fraction;
                colors[i] |= (round ? (int) Math.round(component) : (int) component) << shift;
            }
        }
        return colors;
    }

    private static final int[] LIME_PALETTE = new int[]{
            0xFF020017, 0xFF0602AC, 0xFF0602AC, 0xFF0605AC, 0xFF0708AD, 0xFF0708AD, 0xFF070BAD, 0xFF070EAD, 0xFF0810AE, 0xFF0810AE, 0xFF0812AE, 0xFF0914AE, 0xFF0914AE, 0xFF0916AF, 0xFF0A18AF, 0xFF0A1AAF,
            0xFF0A1AAF, 0xFF0A1CB0, 0xFF0B1DB0, 0xFF0B1DB0, 0xFF0B1FB0, 0xFF0B20B1, 0xFF0C22B1, 0xFF0C22B1, 0xFF0C23B1, 0xFF0C25B1, 0xFF0C25B1, 0xFF0C26B2, 0xFF0C28B2, 0xFF0D29B2, 0xFF0D29B2, 0xFF0D2AB3,
            0xFF0D2CB3, 0xFF0D2CB3, 0xFF0D2DB3, 0xFF0D2EB3, 0xFF0E30B3, 0xFF0E30B3, 0xFF0E31B4, 0xFF0E32B4, 0xFF0E32B4, 0xFF0E34B4, 0xFF0E35B4, 0xFF0E36B4, 0xFF0E36B4, 0xFF0E37B4, 0xFF0E38B5, 0xFF0E38B5,
            0xFF0E3AB5, 0xFF0E3BB5, 0xFF0E3CB5, 0xFF0E3CB5, 0xFF0E3DB5, 0xFF0E3EB5, 0xFF0E3EB5, 0xFF0E40B5, 0xFF0E41B5, 0xFF0D42B5, 0xFF0D42B5, 0xFF0D43B5, 0xFF0D44B5, 0xFF0D44B5, 0xFF0D46B5, 0xFF0D47B5,
            0xFF0C48B5, 0xFF0C48B5, 0xFF0C49B5, 0xFF0C4AB5, 0xFF0C4AB5, 0xFF0C4BB5, 0xFF0B4DB4, 0xFF0B4EB4, 0xFF0B4EB4, 0xFF0B4FB4, 0xFF0B50B4, 0xFF0B50B4, 0xFF0A51B3, 0xFF0A53B3, 0xFF0A54B3, 0xFF0A54B3,
            0xFF0955B2, 0xFF0956B2, 0xFF0956B2, 0xFF0857B1, 0xFF0858B0, 0xFF085AB0, 0xFF085AB0, 0xFF075CAE, 0xFF065EAE, 0xFF065FAD, 0xFF0660AC, 0xFF0660AC, 0xFF0661AA, 0xFF0662A9, 0xFF0764A8, 0xFF0764A8,
            0xFF0865A7, 0xFF0A66A5, 0xFF0A66A5, 0xFF0B67A4, 0xFF0D69A2, 0xFF0F6AA1, 0xFF0F6AA1, 0xFF116BA0, 0xFF136C9E, 0xFF136C9E, 0xFF146D9D, 0xFF166E9B, 0xFF186F99, 0xFF186F99, 0xFF1A7097, 0xFF1B7296,
            0xFF1B7296, 0xFF1D7394, 0xFF1E7492, 0xFF1F7591, 0xFF1F7591, 0xFF21768F, 0xFF22778D, 0xFF22778D, 0xFF23788B, 0xFF247989, 0xFF257A87, 0xFF257A87, 0xFF277C85, 0xFF287D83, 0xFF287D83, 0xFF287E81,
            0xFF297F7F, 0xFF2A807D, 0xFF2A807D, 0xFF2B817B, 0xFF2C8279, 0xFF2C8279, 0xFF2C8377, 0xFF2D8475, 0xFF2E8572, 0xFF2E8572, 0xFF2E8670, 0xFF2E876E, 0xFF2E876E, 0xFF2F896C, 0xFF2F8A69, 0xFF308B67,
            0xFF308B67, 0xFF308C64, 0xFF308D62, 0xFF308D62, 0xFF308E60, 0xFF308F5D, 0xFF31905B, 0xFF31905B, 0xFF319159, 0xFF319256, 0xFF319256, 0xFF329354, 0xFF329452, 0xFF339550, 0xFF339550, 0xFF34964E,
            0xFF34974C, 0xFF34974C, 0xFF35984A, 0xFF369948, 0xFF379A47, 0xFF379A47, 0xFF389B45, 0xFF399C43, 0xFF399C43, 0xFF3A9D41, 0xFF3B9E40, 0xFF3C9E3E, 0xFF3C9E3E, 0xFF3D9F3C, 0xFF3EA03B, 0xFF3EA03B,
            0xFF40A139, 0xFF41A238, 0xFF42A336, 0xFF42A336, 0xFF44A334, 0xFF45A433, 0xFF45A433, 0xFF47A531, 0xFF48A630, 0xFF4AA72E, 0xFF4AA72E, 0xFF4BA82D, 0xFF4DA92C, 0xFF4DA92C, 0xFF4FA92A, 0xFF51AA29,
            0xFF52AB27, 0xFF52AB27, 0xFF54AC26, 0xFF56AC24, 0xFF56AC24, 0xFF57AD23, 0xFF5AAE22, 0xFF5BAF20, 0xFF5BAF20, 0xFF5DAF1F, 0xFF5FB01E, 0xFF5FB01E, 0xFF61B11C, 0xFF63B11B, 0xFF65B21A, 0xFF65B21A,
            0xFF67B318, 0xFF69B417, 0xFF69B417, 0xFF6BB415, 0xFF6DB514, 0xFF6FB613, 0xFF6FB613, 0xFF71B712, 0xFF73B710, 0xFF73B710, 0xFF75B80F, 0xFF77B80E, 0xFF79B90C, 0xFF79B90C, 0xFF7BBA0B, 0xFF7DBA0A,
            0xFF7DBA0A, 0xFF80BB08, 0xFF82BC07, 0xFF84BC06, 0xFF84BC06, 0xFF86BD06, 0xFF88BD05, 0xFF88BD05, 0xFF8ABE04, 0xFF8DBF04, 0xFF8FBF03, 0xFF8FBF03, 0xFF91C003, 0xFF93C103, 0xFF93C103, 0xFF95C103,
            0xFF97C203, 0xFF9AC202, 0xFF9AC202, 0xFF9CC302, 0xFF9EC303, 0xFF9EC303, 0xFFA0C403, 0xFFA2C403, 0xFFA4C503, 0xFFA4C503, 0xFFA7C603, 0xFFA9C603, 0xFFA9C603, 0xFFABC704, 0xFFADC704, 0xFFAFC804,
            0xFFAFC804, 0xFFB1C805, 0xFFB3C905, 0xFFB3C905, 0xFFB5C906, 0xFFB7CA06, 0xFFB9CB07, 0xFFB9CB07, 0xFFBDCC09, 0xFFBFCD0A, 0xFFC1CD0B, 0xFFC3CE0B, 0xFFC3CE0B, 0xFFC4CE0C, 0xFFC6CF0E, 0xFFC8CF0F,
            0xFFC8CF0F, 0xFFCAD010, 0xFFCCD111, 0xFFCCD111, 0xFFCED112, 0xFFCFD213, 0xFFD1D214, 0xFFD1D214, 0xFFD3D315, 0xFFD4D417, 0xFFD4D417, 0xFFD6D418, 0xFFD8D519, 0xFFDAD51A, 0xFFDAD51A, 0xFFDBD61C,
            0xFFDDD71D, 0xFFDDD71D, 0xFFDED71E, 0xFFE0D820, 0xFFE1D921, 0xFFE1D921, 0xFFE3DA22, 0xFFE4DA24, 0xFFE4DA24, 0xFFE6DB25, 0xFFE7DC27, 0xFFE9DC28, 0xFFE9DC28, 0xFFEADD2A, 0xFFEBDE2C, 0xFFEBDE2C,
            0xFFECDF2D, 0xFFEEDF2F, 0xFFEFE031, 0xFFEFE031, 0xFFF0E132, 0xFFF1E235, 0xFFF1E235, 0xFFF2E236, 0xFFF3E338, 0xFFF4E43B, 0xFFF4E43B, 0xFFF4E53D, 0xFFF5E63F, 0xFFF5E63F, 0xFFF5E742, 0xFFF6E845,
            0xFFF7E948, 0xFFF7E948, 0xFFF7EA4B, 0xFFF8EB4F, 0xFFF8EB4F, 0xFFF8EC53, 0xFFF9ED58, 0xFFFAED5D, 0xFFFAED5D, 0xFFFAEE62, 0xFFFBEF67, 0xFFFBEF67, 0xFFFCF06D, 0xFFFCF073, 0xFFFDF179, 0xFFFDF179,
            0xFFFDF280, 0xFFFEF387, 0xFFFEF387, 0xFFFEF48E, 0xFFFFF496, 0xFFFFF59F, 0xFFFFF59F, 0xFFFFF5A8, 0xFFFFF6B1, 0xFFFFF6B1, 0xFFFFF7BB, 0xFFFEF7C6, 0xFFFEF8D2, 0xFFFEF8D2, 0xFFFDF8DE, 0xFFFBF9EB,
            0xFFFBF9EB
    };

    private static final int[] YELLOW_PALETTE = new int[]{
            0xFF150200, 0xFF350300, 0xFF350400, 0xFF340400, 0xFF340500, 0xFF340600, 0xFF340600, 0xFF330700, 0xFF330800, 0xFF330900, 0xFF330900, 0xFF330A00, 0xFF330A00, 0xFF330B00, 0xFF330B00, 0xFF330C00,
            0xFF330C00, 0xFF330D00, 0xFF320E00, 0xFF320E00, 0xFF320F00, 0xFF320F00, 0xFF321000, 0xFF321000, 0xFF321100, 0xFF321100, 0xFF321200, 0xFF321200, 0xFF321300, 0xFF321400, 0xFF321400, 0xFF321500,
            0xFF331500, 0xFF331600, 0xFF331600, 0xFF331700, 0xFF331800, 0xFF331900, 0xFF331900, 0xFF341A00, 0xFF341B00, 0xFF341B00, 0xFF341C00, 0xFF341C00, 0xFF341D00, 0xFF341D00, 0xFF341E00, 0xFF351E00,
            0xFF351F00, 0xFF352000, 0xFF362000, 0xFF362100, 0xFF362100, 0xFF362200, 0xFF372200, 0xFF372300, 0xFF372300, 0xFF372400, 0xFF382400, 0xFF382500, 0xFF382600, 0xFF392700, 0xFF392700, 0xFF392800,
            0xFF3A2900, 0xFF3A2900, 0xFF3B2A00, 0xFF3B2A00, 0xFF3B2B00, 0xFF3C2B00, 0xFF3C2C00, 0xFF3D2D00, 0xFF3D2D00, 0xFF3E2E00, 0xFF3E2E00, 0xFF3F2F00, 0xFF3F2F00, 0xFF403000, 0xFF403000, 0xFF403100,
            0xFF413200, 0xFF413200, 0xFF423300, 0xFF423300, 0xFF433400, 0xFF433400, 0xFF443500, 0xFF453500, 0xFF463600, 0xFF473700, 0xFF483800, 0xFF483800, 0xFF493900, 0xFF4A3A00, 0xFF4A3A00, 0xFF4B3B00,
            0xFF4B3B00, 0xFF4C3C00, 0xFF4D3C00, 0xFF4E3D00, 0xFF4E3D00, 0xFF4F3E00, 0xFF503F00, 0xFF503F00, 0xFF514000, 0xFF524000, 0xFF534100, 0xFF544100, 0xFF544200, 0xFF554200, 0xFF564300, 0xFF574400,
            0xFF584400, 0xFF584500, 0xFF594500, 0xFF5A4600, 0xFF5C4700, 0xFF5D4800, 0xFF5E4800, 0xFF5E4900, 0xFF5F4900, 0xFF604A00, 0xFF614B00, 0xFF624B00, 0xFF624C00, 0xFF634C00, 0xFF654D00, 0xFF664D00,
            0xFF674E00, 0xFF684E00, 0xFF684F00, 0xFF694F00, 0xFF6A5000, 0xFF6B5100, 0xFF6C5100, 0xFF6D5200, 0xFF6E5200, 0xFF6F5300, 0xFF705300, 0xFF725400, 0xFF735400, 0xFF735500, 0xFF745600, 0xFF755600,
            0xFF765700, 0xFF775800, 0xFF785900, 0xFF7A5900, 0xFF7B5A00, 0xFF7C5A00, 0xFF7D5B00, 0xFF7E5B00, 0xFF7F5C00, 0xFF805D00, 0xFF815D00, 0xFF825E00, 0xFF835E00, 0xFF855F00, 0xFF865F00, 0xFF876000,
            0xFF886000, 0xFF896100, 0xFF8A6200, 0xFF8B6200, 0xFF8C6300, 0xFF8D6300, 0xFF8E6400, 0xFF8F6400, 0xFF916500, 0xFF926600, 0xFF936600, 0xFF946700, 0xFF956800, 0xFF966900, 0xFF976900, 0xFF986A00,
            0xFF996A00, 0xFF9B6B00, 0xFF9C6B00, 0xFF9E6C00, 0xFF9F6C00, 0xFFA06D00, 0xFFA16D00, 0xFFA26E00, 0xFFA36F00, 0xFFA46F00, 0xFFA47000, 0xFFA57000, 0xFFA77100, 0xFFA87100, 0xFFA97200, 0xFFAA7200,
            0xFFAB7300, 0xFFAD7400, 0xFFAE7400, 0xFFAF7500, 0xFFB07500, 0xFFB17600, 0xFFB27600, 0xFFB37700, 0xFFB47800, 0xFFB57900, 0xFFB67900, 0xFFB77A00, 0xFFB87B00, 0xFFB97B00, 0xFFBA7C00, 0xFFBB7C00,
            0xFFBC7D00, 0xFFBE7D00, 0xFFBF7E00, 0xFFC07E00, 0xFFC17F00, 0xFFC27F00, 0xFFC38000, 0xFFC38100, 0xFFC48100, 0xFFC58200, 0xFFC68200, 0xFFC88300, 0xFFC98300, 0xFFCA8400, 0xFFCB8400, 0xFFCC8500,
            0xFFCD8600, 0xFFCE8700, 0xFFCE8700, 0xFFCF8800, 0xFFD08900, 0xFFD18900, 0xFFD28A00, 0xFFD38A00, 0xFFD48B00, 0xFFD58B00, 0xFFD68C00, 0xFFD78D00, 0xFFD88D00, 0xFFD88E00, 0xFFD98E00, 0xFFDA8F00,
            0xFFDB8F00, 0xFFDC9000, 0xFFDD9000, 0xFFDD9100, 0xFFDE9100, 0xFFDF9200, 0xFFE09300, 0xFFE09300, 0xFFE19400, 0xFFE19400, 0xFFE29500, 0xFFE39500, 0xFFE49600, 0xFFE59700, 0xFFE59700, 0xFFE69800,
            0xFFE79900, 0xFFE89A00, 0xFFE89A00, 0xFFE99B00, 0xFFE99B00, 0xFFEA9C00, 0xFFEB9C00, 0xFFEC9D00, 0xFFEC9D00, 0xFFED9E00, 0xFFEE9F00, 0xFFEE9F00, 0xFFEFA000, 0xFFEFA000, 0xFFF0A100, 0xFFF0A100,
            0xFFF0A200, 0xFFF1A200, 0xFFF1A300, 0xFFF1A300, 0xFFF2A400, 0xFFF3A500, 0xFFF3A500, 0xFFF4A600, 0xFFF4A700, 0xFFF5A800, 0xFFF5A800, 0xFFF6A900, 0xFFF6A900, 0xFFF7AA00, 0xFFF7AB00, 0xFFF8AB00,
            0xFFF8AC00, 0xFFF8AC00, 0xFFF8AD00, 0xFFF9AD00, 0xFFF9AE00, 0xFFF9AE00, 0xFFF9AF00, 0xFFFAAF00, 0xFFFAB000, 0xFFFAB100, 0xFFFBB100, 0xFFFBB200, 0xFFFBB200, 0xFFFBB300, 0xFFFCB300, 0xFFFCB400,
            0xFFFCB400, 0xFFFCB500, 0xFFFCB500, 0xFFFCB600, 0xFFFCB700, 0xFFFDB800, 0xFFFDB800, 0xFFFDB900, 0xFFFDBA00, 0xFFFDBA00, 0xFFFDBB00, 0xFFFDBB00, 0xFFFDBC00, 0xFFFEBD00, 0xFFFEBD00, 0xFFFEBE00,
            0xFFFEBE00, 0xFFFEBF00, 0xFFFEBF00, 0xFFFEC000, 0xFFFEC000, 0xFFFEC100, 0xFFFEC100, 0xFFFEC200, 0xFFFEC300, 0xFFFEC300, 0xFFFEC400, 0xFFFEC400, 0xFFFEC500, 0xFFFEC500, 0xFFFEC600, 0xFFFDC700,
            0xFFFDC800, 0xFFFDC800, 0xFFFDC900, 0xFFFDCA00, 0xFFFDCA00, 0xFFFDCB00, 0xFFFCCB00, 0xFFFCCC00, 0xFFFCCC00, 0xFFFCCD00, 0xFFFCCD00, 0xFFFCCE00, 0xFFFCCF00, 0xFFFBCF00, 0xFFFBD000, 0xFFFBD000,
            0xFFFBD100, 0xFFFAD100, 0xFFFAD200, 0xFFFAD200, 0xFFFAD300, 0xFFFAD300, 0xFFFAD400, 0xFFFAD500, 0xFFF9D500, 0xFFF9D600, 0xFFF9D600, 0xFFF9D700, 0xFFF8D800, 0xFFF8D900, 0xFFF8D900, 0xFFF8DA00,
            0xFFF7DA00, 0xFFF7DB00, 0xFFF7DC00, 0xFFF6DC00, 0xFFF6DD00, 0xFFF6DD00, 0xFFF6DE00, 0xFFF5DE00, 0xFFF5DF00, 0xFFF5DF00, 0xFFF5E000, 0xFFF4E100, 0xFFF4E100, 0xFFF4E200, 0xFFF3E200, 0xFFF3E300,
            0xFFF3E300, 0xFFF2E400, 0xFFF2E400, 0xFFF1E500, 0xFFF1E600, 0xFFF1E600, 0xFFF0E700, 0xFFF0E800, 0xFFF0E900, 0xFFEFE900, 0xFFEFEA00, 0xFFEFEA00, 0xFFEFEB00, 0xFFEEEB00, 0xFFEEEC00, 0xFFEEEC00,
            0xFFEDED00, 0xFFEDEE00, 0xFFEDEE00, 0xFFEDEF00, 0xFFECEF00, 0xFFECF000, 0xFFECF000, 0xFFEBF100, 0xFFEBF100, 0xFFEAF200, 0xFFEAF300, 0xFFE9F300, 0xFFE9F400, 0xFFE9F400, 0xFFE9F500, 0xFFE8F500,
            0xFFE8F600, 0xFFE8F700, 0xFFE8F700, 0xFFE7F800, 0xFFE7F900, 0xFFE7FA00, 0xFFE6FA00, 0xFFE6FB00, 0xFFE6FB00, 0xFFE6FC00, 0xFFE5FC00, 0xFFE5FD00, 0xFFE5FD00, 0xFFE5FE00, 0xFFE5FE00
    };

    private static final int[] GRAY_PALETTE = new int[]{
            /*0xFF010101, 0xFF020202, 0xFF020202, 0xFF030303, 0xFF030303, 0xFF040404, 0xFF040404, 0xFF050505, 0xFF050505, 0xFF060606, 0xFF070707,*/ 0xFF080808, 0xFF090909, 0xFF090909, 0xFF0A0A0A, 0xFF0A0A0A,
            0xFF0B0B0B, 0xFF0B0B0B, 0xFF0C0C0C, 0xFF0D0D0D, 0xFF0D0D0D, 0xFF0E0E0E, 0xFF0E0E0E, 0xFF0F0F0F, 0xFF0F0F0F, 0xFF101010, 0xFF101010, 0xFF111111, 0xFF111111, 0xFF121212, 0xFF131313, 0xFF131313,
            0xFF141414, 0xFF151515, 0xFF161616, 0xFF161616, 0xFF171717, 0xFF171717, 0xFF181818, 0xFF181818, 0xFF191919, 0xFF1A1A1A, 0xFF1A1A1A, 0xFF1B1B1B, 0xFF1B1B1B, 0xFF1C1C1C, 0xFF1C1C1C, 0xFF1D1D1D,
            0xFF1D1D1D, 0xFF1E1E1E, 0xFF1F1F1F, 0xFF1F1F1F, 0xFF202020, 0xFF202020, 0xFF212121, 0xFF212121, 0xFF222222, 0xFF232323, 0xFF232323, 0xFF242424, 0xFF252525, 0xFF262626, 0xFF262626, 0xFF272727,
            0xFF272727, 0xFF282828, 0xFF282828, 0xFF292929, 0xFF292929, 0xFF2A2A2A, 0xFF2A2A2A, 0xFF2B2B2B, 0xFF2C2C2C, 0xFF2C2C2C, 0xFF2D2D2D, 0xFF2D2D2D, 0xFF2E2E2E, 0xFF2E2E2E, 0xFF2F2F2F, 0xFF2F2F2F,
            0xFF303030, 0xFF313131, 0xFF313131, 0xFF323232, 0xFF333333, 0xFF343434, 0xFF343434, 0xFF353535, 0xFF353535, 0xFF363636, 0xFF363636, 0xFF373737, 0xFF383838, 0xFF383838, 0xFF393939, 0xFF393939,
            0xFF3A3A3A, 0xFF3A3A3A, 0xFF3B3B3B, 0xFF3B3B3B, 0xFF3C3C3C, 0xFF3C3C3C, 0xFF3D3D3D, 0xFF3E3E3E, 0xFF3E3E3E, 0xFF3F3F3F, 0xFF404040, 0xFF414141, 0xFF414141, 0xFF424242, 0xFF424242, 0xFF434343,
            0xFF444444, 0xFF444444, 0xFF454545, 0xFF454545, 0xFF464646, 0xFF464646, 0xFF474747, 0xFF474747, 0xFF484848, 0xFF484848, 0xFF494949, 0xFF4A4A4A, 0xFF4A4A4A, 0xFF4B4B4B, 0xFF4B4B4B, 0xFF4C4C4C,
            0xFF4C4C4C, 0xFF4D4D4D, 0xFF4E4E4E, 0xFF4E4E4E, 0xFF4F4F4F, 0xFF505050, 0xFF515151, 0xFF515151, 0xFF525252, 0xFF525252, 0xFF535353, 0xFF535353, 0xFF545454, 0xFF545454, 0xFF555555, 0xFF565656,
            0xFF565656, 0xFF575757, 0xFF575757, 0xFF585858, 0xFF585858, 0xFF595959, 0xFF595959, 0xFF5A5A5A, 0xFF5B5B5B, 0xFF5C5C5C, 0xFF5C5C5C, 0xFF5D5D5D, 0xFF5E5E5E, 0xFF5E5E5E, 0xFF5F5F5F, 0xFF5F5F5F,
            0xFF606060, 0xFF606060, 0xFF616161, 0xFF626262, 0xFF626262, 0xFF636363, 0xFF636363, 0xFF646464, 0xFF646464, 0xFF656565, 0xFF656565, 0xFF666666, 0xFF666666, 0xFF676767, 0xFF686868, 0xFF686868,
            0xFF696969, 0xFF696969, 0xFF6A6A6A, 0xFF6B6B6B, 0xFF6C6C6C, 0xFF6C6C6C, 0xFF6D6D6D, 0xFF6D6D6D, 0xFF6E6E6E, 0xFF6F6F6F, 0xFF6F6F6F, 0xFF707070, 0xFF707070, 0xFF717171, 0xFF717171, 0xFF727272,
            0xFF727272, 0xFF737373, 0xFF747474, 0xFF747474, 0xFF757575, 0xFF757575, 0xFF767676, 0xFF767676, 0xFF777777, 0xFF777777, 0xFF787878, 0xFF797979, 0xFF797979, 0xFF7A7A7A, 0xFF7B7B7B, 0xFF7C7C7C,
            0xFF7C7C7C, 0xFF7D7D7D, 0xFF7D7D7D, 0xFF7E7E7E, 0xFF7E7E7E, 0xFF7F7F7F, 0xFF7F7F7F, 0xFF808080, 0xFF818181, 0xFF818181, 0xFF828282, 0xFF828282, 0xFF838383, 0xFF838383, 0xFF848484, 0xFF848484,
            0xFF858585, 0xFF868686, 0xFF878787, 0xFF878787, 0xFF888888, 0xFF898989, 0xFF898989, 0xFF8A8A8A, 0xFF8A8A8A, 0xFF8B8B8B, 0xFF8B8B8B, 0xFF8C8C8C, 0xFF8D8D8D, 0xFF8D8D8D, 0xFF8E8E8E, 0xFF8E8E8E,
            0xFF8F8F8F, 0xFF8F8F8F, 0xFF909090, 0xFF909090, 0xFF919191, 0xFF919191, 0xFF929292, 0xFF939393, 0xFF939393, 0xFF949494, 0xFF949494, 0xFF959595, 0xFF969696, 0xFF979797, 0xFF979797, 0xFF989898,
            0xFF999999, 0xFF999999, 0xFF9A9A9A, 0xFF9A9A9A, 0xFF9B9B9B, 0xFF9B9B9B, 0xFF9C9C9C, 0xFF9C9C9C, 0xFF9D9D9D, 0xFF9D9D9D, 0xFF9E9E9E, 0xFF9F9F9F, 0xFF9F9F9F, 0xFFA0A0A0, 0xFFA0A0A0, 0xFFA1A1A1,
            0xFFA1A1A1, 0xFFA2A2A2, 0xFFA2A2A2, 0xFFA3A3A3, 0xFFA4A4A4, 0xFFA5A5A5, 0xFFA5A5A5, 0xFFA6A6A6, 0xFFA7A7A7, 0xFFA7A7A7, 0xFFA8A8A8, 0xFFA8A8A8, 0xFFA9A9A9, 0xFFA9A9A9, 0xFFAAAAAA, 0xFFABABAB,
            0xFFABABAB, 0xFFACACAC, 0xFFACACAC, 0xFFADADAD, 0xFFADADAD, 0xFFAEAEAE, 0xFFAEAEAE, 0xFFAFAFAF, 0xFFAFAFAF, 0xFFB0B0B0, 0xFFB1B1B1, 0xFFB2B2B2, 0xFFB2B2B2, 0xFFB3B3B3, 0xFFB4B4B4, 0xFFB4B4B4,
            0xFFB5B5B5, 0xFFB5B5B5, 0xFFB6B6B6, 0xFFB6B6B6, 0xFFB7B7B7, 0xFFB8B8B8, 0xFFB8B8B8, 0xFFB9B9B9, 0xFFB9B9B9, 0xFFBABABA, 0xFFBABABA, 0xFFBBBBBB, 0xFFBBBBBB, 0xFFBCBCBC, 0xFFBDBDBD, 0xFFBDBDBD,
            0xFFBEBEBE, 0xFFBEBEBE, 0xFFBFBFBF, 0xFFBFBFBF, 0xFFC0C0C0, 0xFFC1C1C1, 0xFFC2C2C2, 0xFFC2C2C2, 0xFFC3C3C3, 0xFFC4C4C4, 0xFFC4C4C4, 0xFFC5C5C5, 0xFFC5C5C5, 0xFFC6C6C6, 0xFFC6C6C6, 0xFFC7C7C7,
            0xFFC7C7C7, 0xFFC8C8C8, 0xFFC8C8C8, 0xFFC9C9C9, 0xFFCACACA, 0xFFCACACA, 0xFFCBCBCB, 0xFFCBCBCB, 0xFFCCCCCC, 0xFFCCCCCC, 0xFFCDCDCD, 0xFFCECECE, 0xFFCFCFCF, 0xFFD0D0D0, 0xFFD0D0D0, 0xFFD1D1D1,
            0xFFD1D1D1, 0xFFD2D2D2, 0xFFD2D2D2, 0xFFD3D3D3, 0xFFD3D3D3, 0xFFD4D4D4, 0xFFD4D4D4, 0xFFD5D5D5, 0xFFD6D6D6, 0xFFD6D6D6, 0xFFD7D7D7, 0xFFD7D7D7, 0xFFD8D8D8, 0xFFD8D8D8, 0xFFD9D9D9, 0xFFD9D9D9,
            0xFFDADADA, 0xFFDADADA, 0xFFDBDBDB, 0xFFDCDCDC, 0xFFDDDDDD, 0xFFDDDDDD, 0xFFDEDEDE, 0xFFDFDFDF, 0xFFDFDFDF, 0xFFE0E0E0, 0xFFE0E0E0, 0xFFE1E1E1, 0xFFE2E2E2, 0xFFE2E2E2, 0xFFE3E3E3, 0xFFE3E3E3,
            0xFFE4E4E4, 0xFFE4E4E4, 0xFFE5E5E5, 0xFFE5E5E5, 0xFFE6E6E6, 0xFFE6E6E6, 0xFFE7E7E7, 0xFFE8E8E8, 0xFFE8E8E8, 0xFFE9E9E9, 0xFFE9E9E9, 0xFFEAEAEA, 0xFFEAEAEA, 0xFFEBEBEB, 0xFFECECEC, 0xFFEDEDED,
            0xFFEDEDED, 0xFFEEEEEE, 0xFFEFEFEF, 0xFFEFEFEF, 0xFFF0F0F0, 0xFFF0F0F0, 0xFFF1F1F1, 0xFFF1F1F1, 0xFFF2F2F2, 0xFFF2F2F2, 0xFFF3F3F3, 0xFFF4F4F4, 0xFFF4F4F4, 0xFFF5F5F5, 0xFFF5F5F5, 0xFFF6F6F6,
            0xFFF6F6F6, 0xFFF7F7F7, 0xFFF8F8F8, 0xFFF8F8F8, 0xFFF9F9F9, 0xFFFAFAFA, 0xFFFBFBFB, 0xFFFBFBFB, 0xFFFCFCFC, 0xFFFCFCFC, 0xFFFDFDFD, 0xFFFDFDFD, 0xFFFEFEFE, 0xFFFEFEFE, 0xFFFEFEFE, 0xFFFFFFFF
    };

    private static final int[] GLOW_PALETTE = new int[]{
            0xFF100101, 0xFF080101, 0xFF0A0102, 0xFF0C0202, 0xFF0D0203, 0xFF0F0203, 0xFF110203, 0xFF130204, 0xFF150204, 0xFF170204, 0xFF180305, 0xFF1A0305, 0xFF1C0305, 0xFF1E0306, 0xFF200406, 0xFF220407,
            0xFF230407, 0xFF250407, 0xFF270508, 0xFF290508, 0xFF2B0508, 0xFF2D0509, 0xFF2F0509, 0xFF310509, 0xFF330509, 0xFF35060A, 0xFF37060A, 0xFF39060A, 0xFF3B070B, 0xFF3C070C, 0xFF3E070C, 0xFF40070C,
            0xFF42080D, 0xFF43080D, 0xFF45080D, 0xFF47080D, 0xFF49080E, 0xFF4B080E, 0xFF4D080E, 0xFF4F090F, 0xFF510910, 0xFF530910, 0xFF550910, 0xFF580A11, 0xFF5B0A11, 0xFF5E0A11, 0xFF610B12, 0xFF640B13,
            0xFF670C14, 0xFF690C14, 0xFF6A0C15, 0xFF6C0C15, 0xFF6E0C15, 0xFF700C15, 0xFF710D16, 0xFF730D16, 0xFF750D16, 0xFF770D16, 0xFF790E17, 0xFF7B0E17, 0xFF7D0E18, 0xFF7F0F18, 0xFF810F19, 0xFF830F19,
            0xFF850F19, 0xFF870F1A, 0xFF880F1A, 0xFF8A0F1A, 0xFF8C0F1A, 0xFF8E101B, 0xFF90101B, 0xFF92101C, 0xFF93111C, 0xFF95111D, 0xFF97111D, 0xFF99111D, 0xFF9B121E, 0xFF9D121E, 0xFF9F121E, 0xFFA0121E,
            0xFFA2121F, 0xFFA4121F, 0xFFA61220, 0xFFA81320, 0xFFAA1321, 0xFFAC1321, 0xFFAE1321, 0xFFB01422, 0xFFB21422, 0xFFB41422, 0xFFB61523, 0xFFB71523, 0xFFB91523, 0xFFBB1523, 0xFFBD1524, 0xFFBE1524,
            0xFFC01524, 0xFFC21525, 0xFFC41625, 0xFFC61626, 0xFFC81626, 0xFFCA1727, 0xFFCC1727, 0xFFCD1727, 0xFFCE1827, 0xFFCE1826, 0xFFCF1926, 0xFFCF1A26, 0xFFCF1A25, 0xFFD01B25, 0xFFD01C24, 0xFFD11D24,
            0xFFD11D23, 0xFFD21E23, 0xFFD21E23, 0xFFD31F23, 0xFFD31F22, 0xFFD42022, 0xFFD42122, 0xFFD42121, 0xFFD52221, 0xFFD52320, 0xFFD62420, 0xFFD6241F, 0xFFD7251F, 0xFFD7251F, 0xFFD8261F, 0xFFD8261E,
            0xFFD9271E, 0xFFD9271E, 0xFFD9281E, 0xFFDA281D, 0xFFDA291D, 0xFFDB2A1C, 0xFFDB2B1C, 0xFFDC2C1B, 0xFFDC2C1B, 0xFFDD2D1B, 0xFFDD2D1A, 0xFFDE2E1A, 0xFFDE2E1A, 0xFFDE2F1A, 0xFFDF3019, 0xFFDF3019,
            0xFFE03118, 0xFFE03218, 0xFFE13317, 0xFFE13317, 0xFFE23417, 0xFFE23416, 0xFFE33516, 0xFFE33516, 0xFFE43615, 0xFFE43715, 0xFFE43715, 0xFFE53815, 0xFFE53914, 0xFFE63A14, 0xFFE63A14, 0xFFE73B13,
            0xFFE73B13, 0xFFE83C12, 0xFFE83D12, 0xFFE93D11, 0xFFE93E11, 0xFFE93E11, 0xFFEA3F11, 0xFFEA3F10, 0xFFEB4010, 0xFFEB4110, 0xFFEC410F, 0xFFEC420F, 0xFFED430E, 0xFFED440E, 0xFFEE440D, 0xFFEE450D,
            0xFFEE450D, 0xFFEF460D, 0xFFEF460C, 0xFFF0470C, 0xFFF0480C, 0xFFF1480B, 0xFFF1490B, 0xFFF24A0A, 0xFFF24B0A, 0xFFF34B09, 0xFFF34C09, 0xFFF34C09, 0xFFF44D09, 0xFFF44D08, 0xFFF54E08, 0xFFF54E08,
            0xFFF64F08, 0xFFF75007, 0xFFF75007, 0xFFF75106, 0xFFF85206, 0xFFF85305, 0xFFF85305, 0xFFF95405, 0xFFF95404, 0xFFFA5504, 0xFFFA5504, 0xFFFB5604, 0xFFFC5703, 0xFFFC5703, 0xFFFC5802, 0xFFFD5902,
            0xFFFD5A01, 0xFFFD5A01, 0xFFFE5B01, 0xFFFE5B00, 0xFFFF5C00, 0xFFFF5D00, 0xFFFF5E00, 0xFFFF5F00, 0xFFFF6000, 0xFFFF6100, 0xFFFF6200, 0xFFFF6400, 0xFFFF6500, 0xFFFF6600, 0xFFFF6700, 0xFFFF6900,
            0xFFFF6A00, 0xFFFF6B00, 0xFFFF6C00, 0xFFFF6D00, 0xFFFF6E00, 0xFFFF6F00, 0xFFFF7100, 0xFFFF7200, 0xFFFF7300, 0xFFFF7400, 0xFFFF7500, 0xFFFF7600, 0xFFFF7700, 0xFFFF7800, 0xFFFF7900, 0xFFFF7B00,
            0xFFFF7C00, 0xFFFF7E00, 0xFFFF7F00, 0xFFFF8000, 0xFFFF8100, 0xFFFF8200, 0xFFFF8300, 0xFFFF8400, 0xFFFF8500, 0xFFFF8600, 0xFFFF8800, 0xFFFF8900, 0xFFFF8A00, 0xFFFF8B00, 0xFFFF8C00, 0xFFFF8D00,
            0xFFFF8E00, 0xFFFF8F00, 0xFFFF9100, 0xFFFF9200, 0xFFFF9300, 0xFFFF9500, 0xFFFF9600, 0xFFFF9700, 0xFFFF9800, 0xFFFF9900, 0xFFFF9A00, 0xFFFF9B00, 0xFFFF9C00, 0xFFFF9D00, 0xFFFF9E00, 0xFFFFA000,
            0xFFFFA100, 0xFFFFA200, 0xFFFFA300, 0xFFFFA400, 0xFFFFA600, 0xFFFFA700, 0xFFFFA800, 0xFFFFA900, 0xFFFFAA00, 0xFFFFAC00, 0xFFFFAD00, 0xFFFFAE00, 0xFFFFAF00, 0xFFFFB000, 0xFFFFB100, 0xFFFFB200,
            0xFFFFB300, 0xFFFFB400, 0xFFFFB500, 0xFFFFB600, 0xFFFFB800, 0xFFFFB900, 0xFFFFBA00, 0xFFFFBC00, 0xFFFFBD00, 0xFFFFBE00, 0xFFFFBF00, 0xFFFFC000, 0xFFFFC100, 0xFFFFC200, 0xFFFFC400, 0xFFFFC500,
            0xFFFFC600, 0xFFFFC700, 0xFFFFC800, 0xFFFFC900, 0xFFFFCA00, 0xFFFFCB00, 0xFFFFCC00, 0xFFFFCE00, 0xFFFFCF00, 0xFFFFD000, 0xFFFFD200, 0xFFFFD300, 0xFFFFD400, 0xFFFFD500, 0xFFFFD600, 0xFFFFD700,
            0xFFFFD800, 0xFFFFD900, 0xFFFFDA01, 0xFFFFDA03, 0xFFFFDB05, 0xFFFFDB08, 0xFFFFDB0A, 0xFFFFDB0C, 0xFFFFDC0F, 0xFFFFDC11, 0xFFFFDD14, 0xFFFFDD16, 0xFFFFDE18, 0xFFFFDE1A, 0xFFFFDE1D, 0xFFFFDF1F,
            0xFFFFDF22, 0xFFFFDF24, 0xFFFFE026, 0xFFFFE028, 0xFFFFE02B, 0xFFFFE02D, 0xFFFFE12F, 0xFFFFE132, 0xFFFFE134, 0xFFFFE237, 0xFFFFE239, 0xFFFFE33C, 0xFFFFE33E, 0xFFFFE440, 0xFFFFE442, 0xFFFFE445,
            0xFFFFE447, 0xFFFFE549, 0xFFFFE54B, 0xFFFFE54E, 0xFFFFE550, 0xFFFFE652, 0xFFFFE655, 0xFFFFE757, 0xFFFFE75A, 0xFFFFE85C, 0xFFFFE85F, 0xFFFFE861, 0xFFFFE963, 0xFFFFE965, 0xFFFFE968, 0xFFFFE96A,
            0xFFFFEA6D, 0xFFFFEA6F, 0xFFFFEA71, 0xFFFFEB73, 0xFFFFEB76, 0xFFFFEB78, 0xFFFFEC7A, 0xFFFFEC7D, 0xFFFFED7F, 0xFFFFED82, 0xFFFFED84, 0xFFFFEE86, 0xFFFFEE88, 0xFFFFEE8A, 0xFFFFEF8D, 0xFFFFEF8F,
            0xFFFFEF91, 0xFFFFEF94, 0xFFFFF096, 0xFFFFF099, 0xFFFFF09B, 0xFFFFF09D, 0xFFFFF19F, 0xFFFFF1A1, 0xFFFFF2A4, 0xFFFFF2A6, 0xFFFFF3A9, 0xFFFFF3AB, 0xFFFFF3AE, 0xFFFFF4B0, 0xFFFFF4B3, 0xFFFFF4B5,
            0xFFFFF5B7, 0xFFFFF5B9, 0xFFFFF5BB, 0xFFFFF5BE, 0xFFFFF6C0, 0xFFFFF6C2, 0xFFFFF6C4, 0xFFFFF7C7, 0xFFFFF7C9, 0xFFFFF8CC, 0xFFFFF8CE, 0xFFFFF9D1, 0xFFFFF9D3, 0xFFFFF9D6, 0xFFFFF9D8, 0xFFFFFADA,
            0xFFFFFADC, 0xFFFFFADF, 0xFFFFFAE1, 0xFFFFFBE4, 0xFFFFFBE6, 0xFFFFFCE8, 0xFFFFFCEA, 0xFFFFFDED, 0xFFFFFDEF, 0xFFFFFDF1, 0xFFFFFEF4, 0xFFFFFEF6, 0xFFFFFEF9, 0xFFFFFEFB, 0xFFFFFFFD
    };

    private static final float MIN_ENERGY_MINOR_TICK_SPACING_DP = 15f;
    // Clear space required between major labels, as a multiple of the label width.
    private static final float ENERGY_LABEL_GAP_FACTOR = 1f;
    private static final double[] NICE_ENERGY_STEP_MULTIPLIERS = {1, 2, 5, 10};
    private static final int[] ENERGY_MINOR_SUBDIVISIONS = {4, 2};

    // point size is strictly integer to enable building virtual render map for all rows/gaps
    private float STROKE_WIDTH_DP = 1.5f;
    private int POINT_SIZE_DP = 2;
    private float TIME_AXIS_WIDTH_DP = 43f;
    private float TIMESTAMP_MARGIN_LEFT_DP = 2f;
    private float TEXT_FONT_SIZE_DP = 11;
    private float TIMESTAMP_TICK_WIDTH_DP = 8f;
    private float ENERGY_MAJOR_TICK_HEIGHT_DP = 5f;
    private float ENERGY_MINOR_TICK_HEIGHT_DP = 3f;
    private float CHANNEL_AXIS_HEIGHT_DP = 25f;
    private float HANDLE_SIZE_DP = 11f;
    private float HANDLE_TOUCH_RADIUS_DP = 16f;
    private float PADDING_TOP_DP = 0f;
    private float PADDING_RIGHT_DP = 0f;

    private int POINT_SIZE_PX = POINT_SIZE_DP;
    private int lineHeight = 1;
    private float displayLineHeight = 1;
    private boolean fitChannels;

    boolean fitsStoredLines(int lines) {
        return lines <= spectrogramPlotHeightPx(getHeight());
    }

    int linesPerScreen() {
        return Math.max(1, spectrogramPlotHeightPx(getHeight()) / Math.max(1, POINT_SIZE_PX));
    }

    boolean partialLastLine() {
        return spectrogramPlotHeightPx(getHeight()) % POINT_SIZE_PX != 0;
    }
    private int TIME_AXIS_WIDTH_PX = (int) TIME_AXIS_WIDTH_DP;
    private int TIMESTAMP_MARGIN_LEFT_PX = (int) TIMESTAMP_MARGIN_LEFT_DP;
    private int TEXT_FONT_SIZE_PX = (int) TEXT_FONT_SIZE_DP;
    private int TIMESTAMP_TICK_WIDTH_PX = (int) TIMESTAMP_TICK_WIDTH_DP;
    private int ENERGY_MAJOR_TICK_HEIGHT_PX = (int) ENERGY_MAJOR_TICK_HEIGHT_DP;
    private int ENERGY_MINOR_TICK_HEIGHT_PX = (int) ENERGY_MINOR_TICK_HEIGHT_DP;
    private int CHANNEL_AXIS_HEIGHT_PX = (int) CHANNEL_AXIS_HEIGHT_DP;
    private int HANDLE_SIZE_PX = (int) HANDLE_SIZE_DP;
    private int HANDLE_TOUCH_RADIUS_PX = (int) HANDLE_TOUCH_RADIUS_DP;
    private int PADDING_TOP_PX = (int) HANDLE_SIZE_DP / 2;
    private int PADDING_RIGHT_PX = (int) HANDLE_SIZE_DP;


    // gap band appearance
    private static final int GAP_BAND_COLOR = 0xFF000000;
    private static final int GAP_MISMATCH_TEXT_COLOR = 0xFFFF9800; // amber warning
    private static final float GAP_LABEL_VERTICAL_PADDING_DP = 2f;

    // region handle constants
    public static final int HANDLE_NONE = 0;
    public static final int HANDLE_BG_LEFT = 1;
    public static final int HANDLE_BG_RIGHT = 2;
    public static final int HANDLE_FG_LEFT = 3;
    public static final int HANDLE_FG_RIGHT = 4;
    public static final int HANDLE_COLOR_BAR_MIN = 5;
    public static final int HANDLE_COLOR_BAR_MAX = 6;

    private static final int HANDLE_COLOR_BG = 0xff70baff;
    private boolean pickingBackground;
    private boolean signed;
    private SpectrogramFrame displayFrame;
    private boolean chartGesture, movedSinceDown;
    private final SpectrogramRatePlot ratePlot = new SpectrogramRatePlot(this);
    private static final int HANDLE_COLOR_FG = 0xffffcc66;

    // cps data
    private AtomSpectraSpectrogramData.Snapshot snapshot = null; // data currently rendered, selection indices refer to it
    private List<AtomSpectraSpectrogramData.SegmentData> segmentsData = null; // snapshot.getSegments()
    private ArrayList<List<float[]>> segmentsBinData = null; // binned segments, cps data only

    // gaps data
    private enum SegmentMismatch {
        NONE,
        DEVICE,
        CALIBRATION,
        BOTH
    }

    private static final class GapMeta {
        final float middleRow;
        final int nextRow;
        final String durationLabel;
        final SegmentMismatch mismatch;

        private GapMeta(int start, int count, String durationLabel, SegmentMismatch mismatch) {
            this.middleRow = start + count * .5f;
            this.nextRow = start + count;
            this.durationLabel = durationLabel;
            this.mismatch = mismatch;
        }
    }

    private List<GapMeta> gapsMeta = null; // gaps information

    // pre-calculated virtual layout, as all segments be rendered into plain image without virtual scroll
    // answers if current virtual row belongs to segment or gap (and which exactly)
    static final class VirtualRowMeta {
        final int segmentIndex; // references segmentsData[segmentIndex]
        final int segmentRowBinIndex; // references segmentsBinData[segmentIndex][segmentRowBinIndex]
        final int gapIndex; // references gapsMeta[gapIndex]

        private VirtualRowMeta(int segmentIndex, int segmentRowBinIndex) {
            this.segmentIndex = segmentIndex;
            this.segmentRowBinIndex = segmentRowBinIndex;
            this.gapIndex = -1;
        }

        private VirtualRowMeta(int gapIndex) {
            this.segmentIndex = -1;
            this.segmentRowBinIndex = -1;
            this.gapIndex = gapIndex;
        }
    }

    // single row per row-bin; gaps use enough rows for their labels
    private VirtualRowMeta[] virtualRowsMeta = null;
    // Prefix counts exist only for multipart pages. A gap uses native pixels
    // even when a data row is stretched or compressed during a gesture.
    private int[] gapRowsBefore;

    private float gapRows(float index) {
        int end = gapRowsBefore.length - 1;
        if (index <= 0) return 0;
        if (index >= end) return gapRowsBefore[end];
        int row = (int) index;
        return gapRowsBefore[row] + (virtualRowsMeta[row].gapIndex >= 0 ? index - row : 0);
    }

    private float timeY(float index, float pitch) {
        if (gapRowsBefore == null || pitch == POINT_SIZE_PX) return index * pitch;
        float gaps = gapRows(index);
        return (index - gaps) * pitch + gaps * POINT_SIZE_PX;
    }

    float timeY(float index) {
        return timeY(index, displayLineHeight);
    }

    private float timeIndex(float y, float pitch) {
        if (gapRowsBefore == null || pitch == POINT_SIZE_PX || y <= 0) return y / pitch;
        int lo = 0, hi = virtualRowsMeta.length;
        if (y >= timeY(hi, pitch)) return hi + (y - timeY(hi, pitch)) / pitch;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (timeY(mid, pitch) <= y) lo = mid;
            else hi = mid;
        }
        float step = virtualRowsMeta[lo].gapIndex >= 0 ? POINT_SIZE_PX : pitch;
        return lo + (y - timeY(lo, pitch)) / step;
    }

    private float timeIndex(float y) {
        return timeIndex(y, displayLineHeight);
    }

    // user selected range
    private float colorBarMinFraction = 0f;
    private float colorBarMaxFraction = 1f;
    private double maxValue = 0;
    private double minValue = 0;
    // global max
    private double spectrogramMaxCps = 0;

    // binning
    private int channelBinning = 1;
    private int spectrumBinning = 1;
    private boolean compactGaps = false;

    // color schema and scale
    private String scale = SCALE_SQRT;
    private String palette = PALETTE_IRON;

    // value->color lookup: palette indexed by scaled (sqrt/log) linear color index
    private int[] colorLut = null;
    private double colorLutInvRange = 0; // 1 / (maxValue - minValue)

    // vertical/horizontal drag
    private int draggingSelectionHandle = HANDLE_NONE;
    private String handleRecordingId;
    private int verticalOffsetPx = 0;
    private int horizontalOffsetPx = 0;
    private final android.widget.OverScroller inertia = new android.widget.OverScroller(getContext());
    private android.view.VelocityTracker velocity;
    private int flingY;
    private int deferredFling, lastFlingStep;
    private long deferredSince;
    private int previewLine, savedOffset;
    private boolean savedFollow;
    private int selectionLines;
    private boolean fitSelectionOnLayout;
    private SelectionBound previewCenter;
    private long restoredCenter = -1;

    void restoreOnLayout(long center, boolean showSelection) {
        restoredCenter = center;
        fitSelectionOnLayout = showSelection;
    }

    void previewVisibilityChanged(boolean show) {
        stopMotion();
        fitSelectionOnLayout = show;
        // The middle of an even interval lies on a row boundary. Rounding
        // through pixels can move that boundary to the previous row.
        if ((show || previewCenter == null) && drawableWindow && intervalLines() > 0
                && boundViewState.pinchBin == 0)
            previewCenter = nearestAnchor(firstLine + intervalLines() / 2);
        else if (show) previewCenter = captureViewportCenterAnchor();
    }

    void discardPreviewPosition() {
        previewCenter = null;
        fitSelectionOnLayout = false;
        selectionLines = 0;
    }

    int linePixels() { return Math.max(1, lineHeight); }

    boolean scrollingTime() {
        return isDragging && !lockVerticalMove || !inertia.isFinished() || deferredFling != 0;
    }

    void stopMotion() {
        inertia.forceFinished(true);
        scrollFraction = 0;
        deferredFling = lastFlingStep = 0;
        deferredSince = 0;
        if (velocity != null) velocity.recycle();
        velocity = null;
    }

    @Override protected void onDetachedFromWindow() {
        zoomFade.clear();
        endPinch();
        cancelSlice();
        stopMotion();
        ratePlot.clearPoint();
        ratePlot.charts.releasePage();
        super.onDetachedFromWindow();
    }

    @Override public void computeScroll() {
        if (!drawableWindow || !inertia.computeScrollOffset() && deferredFling == 0) return;
        int y = inertia.getCurrY();
        int step = y - flingY + deferredFling;
        flingY = y;
        if (step != 0) {
            int move = coastStep(step);
            if (move == 0) return;
            deferredFling = step - move;
            lastFlingStep = Math.abs(move);
            scrollTime(move);
        }
        postInvalidateOnAnimation();
    }

    // Only the inertial tail can slow down. Direct finger movement and the true
    // ends of the recording keep their usual semantics. Carry unused distance
    // over to the next page, limiting acceleration when the back buffer arrives.
    private int coastStep(int step) {
        if (!fileGestures()) return step;
        long now = android.os.SystemClock.uptimeMillis();
        int limit = Math.abs(step);
        if (deferredFling != 0) limit = Math.min(limit, lastFlingStep + Math.max(2, lineHeight));
        if (step < 0 ? snapshot.firstRow() > 0
                : snapshot.firstRow() + snapshot.rowCount() < snapshot.totalRows()) {
            int remaining = step < 0 ? verticalOffsetPx :
                    (virtualRowsMeta.length - spectrogramPlotHeightPx(getHeight()) / lineHeight)
                            * lineHeight - verticalOffsetPx;
            // Leave roughly twelve frames for a pending read before hitting the edge.
            if (remaining <= lineHeight && deferredSince != 0 && now - deferredSince > 450) {
                inertia.forceFinished(true);
                deferredFling = 0;
                deferredSince = 0;
                return 0;
            }
            limit = Math.min(limit, Math.max(1, remaining / 12));
        }
        if (limit == Math.abs(step)) deferredSince = 0;
        else if (deferredSince == 0) deferredSince = now;
        return step < 0 ? -limit : limit;
    }

    private float scrollFraction;

    private void scrollTime(int dy) {
        previewCenter = null;
        if (gapRowsBefore == null && intervalLines() > 0) {
            float logical = dy * lineHeight / displayLineHeight + scrollFraction;
            dy = Math.round(logical);
            scrollFraction = logical - dy;
            if (dy == 0) return;
        }
        int before = verticalOffsetPx;
        verticalOffsetPx += dy;
        updateViewport();
        if (stateChangedListener != null)
            stateChangedListener.onTimePan(dy, dy - (verticalOffsetPx - before));
        invalidate();
    }

    // Temporarily change only the projection of known groups. The old page is
    // authoritative for selection/export until the requested scale is ready.
    void previewZoom(int scale, SelectionBound anchor, boolean fromPinch) {
        previewZoom(scale, anchor, fromPinch, null);
    }

    void previewZoom(int scale, SelectionBound anchor, boolean fromPinch, TimeAnchor point) {
        if (!drawableWindow || virtualRowsMeta.length == 0) return;
        if (point != null) anchor = snapshot.atRow(point.row);
        if (anchor == null && (point == null || !gapsMeta.isEmpty())) return;
        if (fromPinch) {
            // Keep the floating-point projection until the worker publishes the next scale.
            pinchX = false;
            projectedCenter = anchor == null ? 0 : virtualIndex(anchor);
            if (point != null) {
                pinchIndex = anchor != null ? indexOfPoint(anchor, point)
                        : (point.row - snapshot.firstRow() + point.fraction) / spectrumBinning;
                pinchFocus = point.focus;
            }
            float pitch = point != null && point.rawLines > 0
                    ? (float) spectrogramPlotHeightPx(getHeight()) / point.rawLines * spectrumBinning
                    : projectedGroupHeight(scale);
            pinchFactor = pitch / displayLineHeight;
            invalidate();
            return;
        }
        int px = Math.max(1, Math.round(POINT_SIZE_PX * (float) spectrumBinning / scale));
        if (px == lineHeight || px > 16 * POINT_SIZE_PX
                || (long) px * virtualRowsMeta.length < spectrogramPlotHeightPx(getHeight())) return;
        savedOffset = verticalOffsetPx;
        savedFollow = autoScroll;
        previewLine = px;
        centerOn(anchor);
    }

    void clearZoomPreview() {
        boolean projected = projectedCenter >= 0;
        projectedCenter = -1;
        if (!pinching && !pinchX && (projected || pinchFactor != 1)) endPinch();
        if (previewLine == 0) return;
        previewLine = 0;
        verticalOffsetPx = savedOffset;
        autoScroll = savedFollow;
        updateViewport();
        invalidate();
    }

    private void fitSelectedInterval() {
        selectionLines = 0;
        if (!drawableWindow || snapshot == null || boundViewState == null
                || !boundViewState.fgSelected && !boundViewState.bgSelected) return;
        SelectionBound left = boundViewState.fgSelected ? fgLeftHandleRow : bgLeftHandleRow;
        SelectionBound right = boundViewState.fgSelected ? fgRightHandleRow : bgRightHandleRow;
        if (left == null || right == null || snapshot.outside(left) || snapshot.outside(right)) return;
        long lo = snapshot.globalRow(left), hi = snapshot.globalRow(right);
        long first = snapshot.globalRow(visibleStartRow), last = snapshot.globalRow(visibleEndRow);
        if (Math.min(lo, hi) >= first && Math.max(lo, hi) <= last) return;
        selectionLines = Math.abs(virtualIndex(left) - virtualIndex(right)) + 3;
        centerOn(snapshot.atRow(lo + (hi - lo) / 2));
    }

    // A pinch only changes the projection of the current immutable page. The
    // selected source rows and the frame used for export stay untouched.
    private float pinchSpan, pinchFocus, pinchFactor = 1;
    private int predictedTimeBin;

    int predictedTimeBin() { return predictedTimeBin; }
    private boolean pinchX, pinching, ignoreGestureTail;
    private boolean pinchAxisLocked;
    private float pinchInitialX, pinchInitialY, pinchCenterX, pinchCenterY;
    private float downX, downY;
    private float projectedOffset = Float.NaN;
    private float projectedCenter = -1;
    // Fractional position on the original page. Never clamp this to the loaded
    // window: a pinch may reveal rows that are still being read.
    private float pinchIndex = Float.NaN;
    private float pinchEdgeOffset;
    private TimeAnchor pinchStart;

    static final class TimeAnchor {
        final long row;
        final float fraction, focus;
        // Capacity requested by an additional spread while the raw page is pending.
        final int rawLines;

        TimeAnchor(long row, float fraction, float focus) {
            this(row, fraction, focus, 0);
        }

        TimeAnchor(long row, float fraction, float focus, int rawLines) {
            this.row = row;
            this.fraction = fraction;
            this.focus = focus;
            this.rawLines = rawLines;
        }

        long center(long total, int lines, int bin) {
            return Math.max(0, Math.min(total - 1, row + Math.round((.5 - focus) * lines * bin)));
        }
    }

    private TimeAnchor pinchPoint() {
        return pinchStart == null ? null : new TimeAnchor(pinchStart.row, pinchStart.fraction, pinchFocus);
    }

    private TimeAnchor capturePinchStart() {
        pinchEdgeOffset = 0;
        if (virtualRowsMeta.length == 0) return null;
        // Blank space beyond the file pivots on its edge. A missing page is
        // different: it may contain real rows, so keep the archive fallback.
        if (pinchIndex < 0 || pinchIndex >= virtualRowsMeta.length) {
            boolean top = pinchIndex < 0;
            if (top ? snapshot.firstRow() != 0
                    : snapshot.firstRow() + snapshot.rowCount() != snapshot.totalRows()) return null;
            float edge = top ? 0 : virtualRowsMeta.length;
            pinchEdgeOffset = (edge - pinchIndex) * displayLineHeight;
            pinchIndex = edge;
        }
        // A pause has no source row. Pin its nearest measured edge and keep
        // the physical distance from that edge to the fingers.
        int i = Math.min((int) pinchIndex, virtualRowsMeta.length - 1);
        if (virtualRowsMeta[i].gapIndex >= 0) {
            SelectionBound near = nearestAnchor(i);
            if (near == null) return null;
            i = virtualIndex(near);
            float edge = i < pinchIndex ? i + 1 : i;
            pinchEdgeOffset += timeY(edge) - timeY(pinchIndex);
            pinchIndex = edge;
        }
        return anchorAt(i, pinchIndex, (pinchCenterY + pinchEdgeOffset - PADDING_TOP_PX)
                / Math.max(1, spectrogramPlotHeightPx(getHeight())));
    }

    private TimeAnchor anchorAt(float index, float focus) {
        return anchorAt(Math.min((int) index, virtualRowsMeta.length - 1), index, focus);
    }

    private TimeAnchor anchorAt(int i, float index, float focus) {
        VirtualRowMeta meta = virtualRowsMeta[i];
        if (meta.segmentIndex < 0) return null;
        int first = timeBinStart(meta);
        int last = segmentsData.get(meta.segmentIndex).binEnd(meta.segmentRowBinIndex, spectrumBinning);
        double pos = (index - i) * (double) (last - first + 1);
        int offset = Math.min((int) pos, last - first);
        long row = snapshot.globalRow(new SelectionBound(meta.segmentIndex, first + offset));
        return new TimeAnchor(row, (float) (pos - offset), focus);
    }

    private float indexOfPoint(SelectionBound bound, TimeAnchor point) {
        int i = virtualIndex(bound);
        VirtualRowMeta meta = virtualRowsMeta[i];
        int first = timeBinStart(meta);
        int last = segmentsData.get(meta.segmentIndex).binEnd(meta.segmentRowBinIndex, spectrumBinning);
        return i + (bound.rowIndex - first + point.fraction) / (last - first + 1);
    }
    private android.animation.ValueAnimator channelSnap;

    boolean fileGestures() {
        return snapshot != null && snapshot.source != null && !snapshot.source.live;
    }

    private float plotWidth() {
        return Math.max(1, getWidth()-TIME_AXIS_WIDTH_PX-PADDING_RIGHT_PX);
    }

    private float startChannelBin() {
        // A coarse manual group can already show the whole spectrum. Start the
        // gesture at its displayed scale, even when each group spans many pixels.
        float fit = snapshot.channelCount() / Math.max(1f, (float)Math.floor(plotWidth()/POINT_SIZE_PX));
        return fitChannels ? fit : Math.min(fit, channelBinning);
    }

    private float columnOrigin() {
        return firstColumn + (horizontalOffsetPx % POINT_SIZE_PX) / (float) POINT_SIZE_PX;
    }

    int channelBinAt(float x) {
        float fraction = (x - TIME_AXIS_WIDTH_PX) / plotWidth();
        int column = (int) (columnOrigin() + fraction * (lastColumn - firstColumn + 1));
        return Math.max(firstColumn, Math.min(column, (snapshot.channelCount() - 1) / channelBinning));
    }

    int probeColumnAt(float x, SelectionBound row) {
        if (!fitChannels) return channelBinAt(x);
        int s = row.segmentIndex;
        float[] values = segmentsBinData.get(s).get(segmentsData.get(s).timeBin(row.rowIndex, spectrumBinning));
        int width = displayColumns(values.length);
        if (width <= 0 || width >= values.length) return channelBinAt(x);
        int pixel = Math.max(0, Math.min(width - 1, (int) ((x - TIME_AXIS_WIDTH_PX) * width / plotWidth())));
        return peakColumn(values, pixel, width, signed);
    }

    private float pinchColumnStart(float span) {
        float count = (snapshot.channelCount()+channelBinning-1)/channelBinning;
        float oldSpan = lastColumn-firstColumn+1;
        return Math.max(0, Math.min(count-span, columnOrigin() + (oldSpan-span)*pinchFocus));
    }

    void endPinch() {
        fixedRates = null;
        pinchStart = null;
        pinchIndex = Float.NaN;
        projectedCenter = -1;
        if (channelSnap != null) {
            channelSnap.cancel();
            channelSnap = null;
        }
        pinching = false;
        pinchFactor = 1;
        invalidate();
    }

    // Keep the focus fixed while settling onto a supported channel group.
    // The worker prepares that group in parallel with this short transition.
    private void snapChannels(float factor) {
        if (Math.abs(factor - pinchFactor) < .04f * factor) return;
        channelSnap = android.animation.ValueAnimator.ofFloat(pinchFactor, factor);
        channelSnap.setDuration(100);
        channelSnap.addUpdateListener(animation -> {
            pinchFactor = (float) animation.getAnimatedValue();
            invalidate();
        });
        channelSnap.start();
    }

    boolean snappingChannels() {
        return channelSnap != null && channelSnap.isRunning();
    }

    private void beginPinch(MotionEvent e) {
        endPinch();
        stopMotion();
        isDragging = false;
        draggingSelectionHandle = HANDLE_NONE;
        if (stateChangedListener != null) stateChangedListener.onStopPan();
        pinchInitialX = Math.abs(e.getX(1)-e.getX());
        pinchInitialY = Math.abs(e.getY(1)-e.getY());
        pinchCenterX = (e.getX()+e.getX(1))/2;
        pinchCenterY = (e.getY()+e.getY(1))/2;
        pinchIndex = timeIndex(snappedVerticalOffsetPx() + pinchCenterY - PADDING_TOP_PX);
        pinchStart = capturePinchStart();
        if (pinchStart == null) pinchIndex = Float.NaN;
        pinchAxisLocked = false;
        pinchFactor = 1;
        pinching = true;
    }

    enum PinchAxis { UNDECIDED, CHANNELS, TIME }

    private PinchAxis pinchAxis(float x, float y, boolean chart, float dx, float dy, boolean pending) {
        boolean moved = Math.hypot(dx, dy) >= android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
        // The pending page can translate even at constant span. Respect an axis
        // chosen at DOWN before considering such a translation.
        if (!moved && !pending) return PinchAxis.UNDECIDED;
        if (chart || x < TIME_AXIS_WIDTH_PX) return PinchAxis.TIME;
        if (y >= spectrogramPlotBottomYpx(getHeight())) return PinchAxis.CHANNELS;
        if (!moved) return PinchAxis.UNDECIDED;
        return Math.abs(dx) >= Math.abs(dy) ? PinchAxis.CHANNELS : PinchAxis.TIME;
    }

    PinchAxis pendingAxis(MotionEvent down, MotionEvent start, MotionEvent sample) {
        float dx = Math.abs(sample.getX(1) - sample.getX()) - Math.abs(start.getX(1) - start.getX());
        float dy = Math.abs(sample.getY(1) - sample.getY()) - Math.abs(start.getY(1) - start.getY());
        return pinchAxis(down.getX(), down.getY(), ratePlot.contains(down.getX(), down.getY()), dx, dy, true);
    }

    private void movePinch(MotionEvent e) {
        if (!pinchAxisLocked) {
            float dx = Math.abs(e.getX(1)-e.getX()) - pinchInitialX;
            float dy = Math.abs(e.getY(1)-e.getY()) - pinchInitialY;
            PinchAxis axis = pinchAxis(downX, downY, chartGesture, dx, dy, false);
            if (axis == PinchAxis.UNDECIDED) return;
            pinchX = axis == PinchAxis.CHANNELS;
            float focus = pinchX ? (pinchCenterX - TIME_AXIS_WIDTH_PX)/plotWidth()
                    : (pinchCenterY - PADDING_TOP_PX)/Math.max(1, spectrogramPlotHeightPx(getHeight()));
            pinchFocus = Math.max(0, Math.min(1, focus));
            pinchSpan = (pinchX ? pinchInitialX : pinchInitialY) + dpToPx(28);
            pinchAxisLocked = true;
        }
        float span = pinchX ? Math.abs(e.getX(1)-e.getX()) : Math.abs(e.getY(1)-e.getY());
        float factor = Math.max(.125f, Math.min(8, (span+dpToPx(28))/pinchSpan));
        if (pinchX) {
            float count = (snapshot.channelCount()+channelBinning-1)/channelBinning;
            pinchFactor = Math.max((lastColumn-firstColumn+1)/count, Math.min(startChannelBin(), factor));
        } else {
            pinchFocus = Math.max(0, Math.min(1, ((e.getY()+e.getY(1))*.5f + pinchEdgeOffset - PADDING_TOP_PX)
                    / Math.max(1, spectrogramPlotHeightPx(getHeight()))));
            if (spectrumBinning == 1 || boundViewState.pinchBin > 0) pinchFactor = factor;
            else pinchFactor = Math.min(spectrumBinning, factor);
        }
        invalidate();
    }

    // An interval can have blank space below the last raw row.
    private boolean shortRecording() {
        int lines = linesPerScreen();
        return snapshot != null && snapshot.firstRow() == 0 && snapshot.totalRows() <= lines
                && virtualRowsMeta.length <= lines;
    }

    private boolean resizingRows() {
        // A contraction first restores ordinary height. The next one can
        // increase grouping even when the entire recording is already visible.
        if (pinchFactor > 1) return spectrumBinning == 1;
        return spectrumBinning == 1 && displayLineHeight > POINT_SIZE_PX
                && (intervalLines() > 0 || shortRecording());
    }

    private float rowPitch() {
        int height = spectrogramPlotHeightPx(getHeight());
        if (returnsToNativePitch((float) height / displayLineHeight, pinchFactor, linesPerScreen()))
            return POINT_SIZE_PX;
        return Math.max(POINT_SIZE_PX, Math.min(height, displayLineHeight * pinchFactor));
    }

    // A spread stores its viewport as a whole number of lines. On reversal,
    // include the half-line lost to rounding before dividing by the scale.
    private static boolean returnsToNativePitch(float capacity, float factor, int nativeLines) {
        return factor < 1 && capacity + .5f >= nativeLines * factor;
    }

    private void finishRowPinch() {
        int height = spectrogramPlotHeightPx(getHeight());
        int capacity = Math.max(1, Math.round(height / rowPitch()));
        boolean nativePitch = capacity >= linesPerScreen();
        float pitch = nativePitch ? POINT_SIZE_PX : (float) height / capacity;
        TimeAnchor point = pinchPoint();
        float offset = timeOffset(pitch);
        endPinch();
        boundViewState.fitTime = false;
        boundViewState.clearIntervalZoom();
        if (!nativePitch) {
            boundViewState.intervalBin = spectrumBinning;
            boundViewState.intervalLines = capacity;
        }
        verticalOffsetPx = gapRowsBefore == null ? Math.round(offset / pitch) * (int) pitch : Math.round(offset);
        updateViewport(point);
        syncViewportToViewState();
        if (snapshot.source.live && capacity >= virtualRowsMeta.length) stateChangedListener.onLivePageExpanded();
        invalidate();
    }

    // Fit mode may stretch a small number of groups to fill the plot. A detail
    // page uses the normal row pitch. Use it for both the anchor and preview.
    private float projectedGroupHeight(int next) {
        // A complete page may leave room below the last group. Each part has
        // its own partial group. Only data rows change height in the preview.
        if (snapshot.rowCount() == snapshot.totalRows()) {
            long groups = 0;
            for (AtomSpectraSpectrogramData.SegmentData part : segmentsData)
                groups += (part.getRowCount() + (long) next - 1) / next;
            int gaps = gapRowsBefore == null ? 0 : gapRowsBefore[virtualRowsMeta.length];
            if (groups + gaps <= linesPerScreen() && virtualRowsMeta.length > gaps)
                return POINT_SIZE_PX * (float) groups / (virtualRowsMeta.length - gaps);
        }
        return POINT_SIZE_PX * (float) spectrumBinning / next;
    }

    boolean canReplayZoomTouch(int next) {
        // A very large zoom-out can expose rows outside the available page.
        // The temporary image then has a different pitch or origin. Never apply
        // coordinates from that image to the new data.
        if (!drawableWindow || virtualRowsMeta.length == 0 || !gapsMeta.isEmpty()) return false;
        int height = spectrogramPlotHeightPx(getHeight());
        float pitch = POINT_SIZE_PX * (float) spectrumBinning / next;
        float remaining = pitch * virtualRowsMeta.length - height;
        if (remaining < 0) return false;
        float offset = timeOffset(pitch);
        return (offset > 0 || snapshot.firstRow() == 0)
                && (offset < remaining || snapshot.firstRow() + snapshot.rowCount() == snapshot.totalRows());
    }

    private float timeOffset(float height) {
        int plot = spectrogramPlotHeightPx(getHeight());
        if (!Float.isNaN(pinchIndex)) return timeY(pinchIndex, height) - pinchFocus * plot;
        if (projectedCenter >= 0)
            return Math.max(0, Math.min(timeY(virtualRowsMeta.length, height) - plot,
                    timeY(projectedCenter, height) - plot * .5f));
        float anchor = timeIndex(displayOffset() + pinchFocus*plot);
        return Math.max(0, Math.min(timeY(virtualRowsMeta.length, height)-plot, timeY(anchor, height)-pinchFocus*plot));
    }

    // The preview may not cover the requested viewport. Compose a second time
    // gesture in source rows, without treating its DOWN as a tap on the new page.
    boolean continueTimeZoom(MotionEvent start, MotionEvent end, PinchAxis axis,
                             int bin, long center, TimeAnchor pending) {
        if (stateChangedListener == null || !drawableWindow || snapshot.source == null || start.getPointerCount() != 2
                || axis == PinchAxis.CHANNELS) return false;
        float initial = Math.abs(start.getY(1) - start.getY());
        float span = Math.abs(end.getY(1) - end.getY());
        float translation = ((end.getY() - start.getY()) + (end.getY(1) - start.getY(1))) * .5f;
        int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
        boolean moved = Math.abs(translation) >= slop;
        float vertical = Math.max(Math.abs(span - initial), Math.abs(translation));
        if (vertical < slop) return false;
        int pad = dpToPx(28);
        float factor = Math.max(.125f, Math.min(8, (span + pad) / (initial + pad)));
        if (bin > 1) factor = Math.min(bin, factor);
        if (factor == 1 && !moved) return false;
        int lines = Math.max(1, Math.min(linesPerScreen(), SpectrogramMemory.rows()));
        int capacity = pending != null && pending.rawLines > 0 ? pending.rawLines : lines;
        boolean resizing = bin == 1 && (factor > 1 || capacity < lines);
        int rawLines = resizing && !returnsToNativePitch(capacity, factor, lines)
                ? Math.max(1, Math.min(lines, Math.round(capacity / factor))) : lines;
        float focus = ((start.getY() + start.getY(1)) * .5f - PADDING_TOP_PX)
                / Math.max(1, spectrogramPlotHeightPx(getHeight()));
        focus = Math.max(0, Math.min(1, focus));
        float target = Math.max(0, Math.min(1, ((end.getY() + end.getY(1)) * .5f - PADDING_TOP_PX)
                / Math.max(1, spectrogramPlotHeightPx(getHeight()))));
        // A second gesture starts on the pending projection. Its center can
        // be outside the old page even when the fingers are over real data.
        double pos = pending == null ? center + (focus - .5) * capacity * bin
                : pending.row + (double) pending.fraction + (focus - pending.focus) * (double) capacity * bin;
        long total = snapshot.totalRows();
        boolean anchored = gapsMeta.isEmpty() && total > 0;
        float virtual = Float.NaN;
        if (!gapsMeta.isEmpty() && resizing) {
            // The displayed projection contains pause bands. Use its grid to
            // find the source row rather than counting a pause as acquisition.
            SelectionBound pivot = snapshot.atRow(pending == null ? center : pending.row);
            if (pivot == null) return false;
            float origin = pending == null ? virtualIndex(pivot) : indexOfPoint(pivot, pending);
            int height = spectrogramPlotHeightPx(getHeight());
            float pitch = (float) height * spectrumBinning / capacity;
            float y = timeY(origin, pitch) + (focus - (pending == null ? .5f : pending.focus)) * height;
            virtual = Math.max(0, Math.min(virtualRowsMeta.length, timeIndex(y, pitch)));
            TimeAnchor hit = anchorAt(virtual, target);
            if (hit == null) {
                SelectionBound near = nearestAnchor((int) virtual);
                if (near == null) return false;
                virtual = virtualIndex(near);
                hit = anchorAt(virtual, target);
            }
            target = Math.max(0, Math.min(1, target + (timeY(virtual, pitch) - y) / height));
            pos = hit.row + (double) hit.fraction;
            anchored = true;
        }
        if (anchored && (pos < 0 || pos > total)) {
            double edge = Math.max(0, Math.min(total, pos));
            target = Math.max(0, Math.min(1, target + (float) ((edge - pos) / capacity / bin)));
            pos = edge;
        }
        if (end.getActionMasked() == MotionEvent.ACTION_MOVE) {
            // Use the pending viewport as the starting point, even when its
            // source page has not arrived. Never change selection coordinates.
            float pitch = POINT_SIZE_PX * (float) spectrumBinning / bin;
            if (anchored) {
                pinchIndex = Float.isNaN(virtual) ? (float) ((pos - snapshot.firstRow()) / spectrumBinning) : virtual;
                projectedCenter = Math.max(0, pinchIndex);
                pinchFocus = target;
            } else {
                SelectionBound anchor = snapshot.atRow(center);
                if (anchor == null) return false;
                pinchIndex = Float.NaN;
                float shift = (focus - .5f) * lines * bin / spectrumBinning * (1 - 1 / factor);
                projectedCenter = Math.max(0, virtualIndex(anchor) + shift);
            }
            pinchX = false;
            pinchFactor = resizing
                    ? (float) spectrogramPlotHeightPx(getHeight()) / rawLines * spectrumBinning / displayLineHeight
                    : pitch * factor / displayLineHeight;
            invalidate();
            return true;
        }
        if (factor > .92f && factor < 1.08f && !moved) return false;
        long fit = 1 + (total - 1) / lines;
        int next = resizing ? 1 : Math.max(1, Math.min(groupingLimit(bin, fit), Math.round(bin / factor)));
        if (next == bin && (!anchored || !moved && rawLines == capacity)) return false;
        pinchFocus = focus;
        predictedTimeBin = factor > 1 ? Math.round(next / factor) : 0;
        long row = Math.min(total - 1, (long) pos);
        TimeAnchor point = anchored ? new TimeAnchor(row, (float) (pos - row), target,
                rawLines < lines ? rawLines : 0) : null;
        long goal = point == null ? zoomCenter(total, center, lines, bin, next, focus)
                : point.center(total, rawLines, next);
        stateChangedListener.onTimePinch(next, goal, next > bin && next == fit, point);
        return true;
    }

    // Stop at the overview once when approaching it from detail. A fresh
    // contraction can continue to the same maximum as the numeric menu.
    private static int groupingLimit(int current, long fit) {
        return current < fit ? (int) Math.min(fit, SpectrogramUIViewState.MAX_SBIN)
                : SpectrogramUIViewState.MAX_SBIN;
    }

    static long zoomCenter(long total, long center, int lines, int bin, int next, float focus) {
        long before = Math.min(total, (long) lines * bin);
        long after = Math.min(total, (long) lines * next);
        long first = Math.max(0, Math.min(total - before, center - before / 2));
        long shifted = first + Math.round((before - after) * (double) focus);
        return Math.max(0, Math.min(total - after, shifted)) + after / 2;
    }

    private void finishPinch() {
        pinching = false;
        if (!pinchAxisLocked || stateChangedListener == null) {
            endPinch();
            return;
        }
        if (pinchFactor > .92f && pinchFactor < 1.08f) {
            finishAtCurrentScale(pinchX ? null : pinchPoint());
            return;
        }
        if (pinchX) {
            int visible = Math.max(1, (int)plotWidth()/POINT_SIZE_PX);
            int next = channelGroup(snapshot.channelCount(), visible, startChannelBin()/pinchFactor);
            float span = next == 0 ? snapshot.channelCount() : visible * next;
            snapChannels(startChannelBin() * visible / span);
            boolean alreadyFull = (long) visible * channelBinning >= snapshot.channelCount();
            if (next == (fitChannels ? 0 : channelBinning) || next == 0 && alreadyFull) {
                if (!snappingChannels()) endPinch();
                return;
            }
            int offset = next == 0 ? 0 : Math.round(pinchColumnStart(span/channelBinning)*channelBinning/next);
            stateChangedListener.onChannelPinch(next, offset*POINT_SIZE_PX, null);
        } else if (resizingRows()) {
            finishRowPinch();
        } else {
            int lines = Math.max(1, Math.min(linesPerScreen(), SpectrogramMemory.rows()));
            int manual = intervalLines();
            boolean cachedPitch = manual > 0 && boundViewState.pinchBin > 0;
            if (!cachedPitch && manual > 0 && manual / pinchFactor <= lines
                    && (spectrumBinning == 1 || pinchFactor < 1)) {
                int count = Math.max(1, Math.min(virtualRowsMeta.length, Math.round(manual / pinchFactor)));
                float h = (float) spectrogramPlotHeightPx(getHeight()) / count;
                float offset = timeOffset(h);
                TimeAnchor point = pinchPoint();
                endPinch();
                boundViewState.intervalLines = count;
                verticalOffsetPx = gapRowsBefore == null ? Math.round(offset / h) * Math.max(1, (int) h)
                        : Math.round(offset);
                updateViewport(point);
                syncViewportToViewState();
                invalidate();
                return;
            }
            long fit = 1 + (snapshot.totalRows() - 1) / lines;
            int current = cachedPitch ? Math.max(1, Math.round(manual * (float) spectrumBinning / lines))
                    : spectrumBinning;
            int limit = groupingLimit(current, fit);
            int next = Math.max(1, Math.min(limit, Math.round(current/pinchFactor)));
            TimeAnchor point = pinchPoint();
            if (next == current) {
                if (!cachedPitch && manual > 0 && pinchFactor < 1) {
                    SelectionBound anchor = captureViewportCenterAnchor();
                    boundViewState.clearIntervalZoom();
                    if (point == null) centerOn(anchor);
                }
                finishAtCurrentScale(point);
                return;
            }
            long focus;
            if (point != null) {
                focus = point.center(snapshot.totalRows(), lines, next);
            } else if (fileGestures() && gapsMeta.isEmpty() && snapshot.rowCount() < snapshot.totalRows()
                    && (manual == 0 || cachedPitch) && !canReplayZoomTouch(next)) {
                // Clamp the preview to the loaded page, but the final goal to the file.
                long center = snapshot.globalRow(captureViewportCenterAnchor());
                focus = zoomCenter(snapshot.totalRows(), center, lines, current, next, pinchFocus);
            } else {
                float h = projectedGroupHeight(next);
                int center = (int) timeIndex(timeOffset(h)+spectrogramPlotHeightPx(getHeight())*.5f, h);
                SelectionBound anchor = nearestAnchor(center);
                focus = anchor == null ? -1 : snapshot.globalRow(anchor);
            }
            predictedTimeBin = pinchFactor > 1 ? Math.round(next / pinchFactor) : 0;
            endPinch();
            stateChangedListener.onTimePinch(next, focus, next > current && next == fit, point);
        }
    }

    private void finishAtCurrentScale(TimeAnchor point) {
        endPinch();
        if (point == null) return;
        if (boundViewState.fitTime) boundViewState.fitPoint = point;
        updateViewport(point);
    }

    static int channelGroup(int columns, int visible, float requested) {
        float fit = (float)columns/visible;
        int group = 0;
        float distance = Math.abs(fit-requested);
        for (int bin : SpectrogramUIViewState.cbinValues()) {
            float delta = Math.abs(bin-requested);
            if (bin < fit && delta < distance) {
                group = bin;
                distance = delta;
            }
        }
        return group;
    }

    private float lastTouchY;
    private float lastTouchX;
    private boolean isDragging;
    private boolean lockHorizontalMove;
    private boolean lockVerticalMove;

    // region selection per segment
    public static final class SelectionBound {
        public final int segmentIndex;
        public final int rowIndex; // original index, not bin!

        final String recording;
        final java.io.File file;
        final long fileRow, global;

        SelectionBound(int segmentIndex, int rowIndex) {
            this(segmentIndex, rowIndex, null, null, -1, -1);
        }

        SelectionBound(int segmentIndex, int rowIndex, String recording, java.io.File file, long fileRow, long global) {
            this.recording = recording;
            this.file = file;
            this.fileRow = fileRow;
            this.global = global;
            this.segmentIndex = segmentIndex;
            this.rowIndex = rowIndex;
        }

        public static SelectionBound zeroIndex() {
            return new SelectionBound(0, 0);
        }

        boolean removedBy(int shift) {
            return segmentIndex == 0 && (shift == AtomSpectraSpectrogramData.SHIFT_SEGMENT_DROPPED || rowIndex < shift);
        }

        // bound after oldest data was removed, see AtomSpectraSpectrogramData.Snapshot.getSelectionShifts();
        // a bound inside removed data moves to the start of what is left
        public SelectionBound shifted(int shift) {
            if (shift == AtomSpectraSpectrogramData.SHIFT_SEGMENT_DROPPED) {
                return segmentIndex > 0 ? new SelectionBound(segmentIndex - 1, rowIndex) : zeroIndex();
            }
            return segmentIndex == 0 ? new SelectionBound(0, Math.max(0, rowIndex - shift)) : this;
        }

        // lexicographic order: segment first, then row within the segment
        public int compareTo(SelectionBound other) {
            if (segmentIndex != other.segmentIndex) {
                return Integer.compare(segmentIndex, other.segmentIndex);
            }
            return Integer.compare(rowIndex, other.rowIndex);
        }
    }

    private SelectionBound bgLeftHandleRow = null;
    private SelectionBound bgRightHandleRow = null;
    private SelectionBound fgLeftHandleRow = null;
    private SelectionBound fgRightHandleRow = null;
    private boolean backgroundHandlesVisible = true;

    // last visible window snapshot (in original cols / spectrogramData row indices) - used for change-detection
    private SelectionBound visibleStartRow = null;
    private SelectionBound visibleEndRow = null;
    private int visibleStartChannel = 0;
    private int visibleEndChannel = -1;
    private int reportedVisibleStartChannel = -1;
    private int reportedVisibleEndChannel = -1;

    private OnSpectrogramStateChangedListener stateChangedListener = null;
    private SpectrogramUIViewState boundViewState = null;

    private static final int TILE = 64;
    private static final int TILE_BYTES = TILE * TILE * 4;
    private final android.util.LruCache<Integer, Bitmap> tiles = new android.util.LruCache<>(128);
    private final android.graphics.Rect sourceRect = new android.graphics.Rect();
    private final Paint pixels = new Paint();
    private final SpectrogramZoomFade zoomFade = new SpectrogramZoomFade();
    private final android.graphics.Rect target = new android.graphics.Rect();
    private int firstLine, lastLine, firstColumn, lastColumn;
    private boolean drawableWindow;
    private boolean autoScroll = true;
    private boolean spectrumRecording = false;
    private boolean recordingFailed;
    private int recordingIntervalSeconds = 0;
    private int rowCount = -1;
    private String statusLabel = "";
    private String rowCountLabel = "";
    private final Paint acquisitionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Paint axisPaint;
    private final Paint erasePaint = new Paint();

    private final int[] tilePixels = new int[TILE * TILE];

    // reused date formatter for time-axis labels
    private final SimpleDateFormat dateFormat = createDateFormat();

    public interface OnSpectrogramStateChangedListener {
        void onRowSelectionChanged();
        default void onSliceChanged() {}
        default void onViewportChanged() {}
        default void onTimePan(int dy, int overflow) {}
        default void onStopPan() {}
        default void onTimePinch(int group, long focus, boolean overview, TimeAnchor point) {}
        default void onLivePageExpanded() {}
        default void onChannelPinch(int group, int offset, SpectrogramUIViewState.EnergyRequest request) {}
        default void onColorChanged() {}
        default void onRateSelection(long first, long last) {}
        default void onRateAxis(boolean peak) {}
        default void onBandSelection(int from, int to) {}
        default void onTimeAxisTap(float x, float y) {}
        default void onEnergyAxisTap() {}

        void onVisibleChannelsChanged(int startChannel, int endChannel);
    }

    public AtomSpectraSpectrogramView(Context context) {
        super(context);

        setupPxValues();
    }

    public AtomSpectraSpectrogramView(Context context, AttributeSet attrs) {
        super(context, attrs);

        setupPxValues();
    }

    public AtomSpectraSpectrogramView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);

        setupPxValues();
    }

    public void setOnSpectrogramStateChangedListener(OnSpectrogramStateChangedListener listener) {
        this.stateChangedListener = listener;
    }

    public SelectionBound getBgLeftHandleRow() {
        return bgLeftHandleRow;
    }

    public SelectionBound getBgRightHandleRow() {
        return bgRightHandleRow;
    }

    public SelectionBound getFgLeftHandleRow() {
        return fgLeftHandleRow;
    }

    public SelectionBound getFgRightHandleRow() {
        return fgRightHandleRow;
    }

    public int getVisibleStartChannel() {
        return visibleStartChannel;
    }

    public int getVisibleEndChannel() {
        return visibleEndChannel;
    }

    public AtomSpectraSpectrogramData.Snapshot getSnapshot() {
        return snapshot;
    }

    public SelectionBound getVisibleStartRow() { return visibleStartRow; }
    public SelectionBound getVisibleEndRow() { return visibleEndRow; }
    public SelectionBound rowAt(float y) {
        if (previewLine != 0 || virtualRowsMeta == null || virtualRowsMeta.length == 0 || visibleStartRow == null || visibleEndRow == null) return null;
        // Taps report actual rows. Only drag handles snap to the nearest row in a gap.
        if (y < PADDING_TOP_PX || y >= spectrogramPlotBottomYpx(getHeight()) || lineHeight <= 0) return null;
        float local = y - PADDING_TOP_PX + snappedVerticalOffsetPx();
        if (local < 0) return null;
        int index = (int) timeIndex(local);
        if (index >= virtualRowsMeta.length || virtualRowsMeta[index].gapIndex >= 0) return null;
        VirtualRowMeta meta = virtualRowsMeta[index];
        SelectionBound hit = new SelectionBound(meta.segmentIndex, timeBinStart(meta));
        return hit.compareTo(visibleEndRow) <= 0 ? hit : null;
    }
    public int getVisibleEndSegmentIndex() {
        return visibleEndRow != null ? visibleEndRow.segmentIndex : 0;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!drawableWindow) canvas.drawColor(Color.BLACK);
        if (drawableWindow && slice != null && fileGestures() && !pinching && pinchFactor == 1
                && projectedCenter < 0 && android.os.Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated()) {
            if (sliceBackdrop == null) sliceBackdrop = new SliceBackdrop();
            sliceBackdrop.draw(canvas);
            drawRegionHandles(canvas);
            ratePlot.drawProbe(canvas);
        } else if (drawableWindow) drawWindow(canvas, true);
        else renderEmptyView(canvas, getWidth(), getHeight());
        if (snapshot == null || snapshot.source == null || snapshot.source.live) drawAcquisitionLabels(canvas);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);

        if (changed) {
            zoomFade.clear();
            SelectionBound cachedCenter = drawableWindow && boundViewState != null
                    && boundViewState.pinchBin > 0 && intervalLines() > 0 && lastLine >= firstLine
                    ? nearestAnchor((firstLine + lastLine) / 2) : null;
            if (cachedCenter != null) restoreViewportCenter(cachedCenter);
            updateViewport();
            if (restoredCenter >= 0 && drawableWindow && snapshot != null) {
                long center = restoredCenter;
                restoredCenter = -1;
                if (!boundViewState.fitTime) centerOn(snapshot.atRow(center));
            }
            if (fitSelectionOnLayout) {
                fitSelectionOnLayout = false;
                fitSelectedInterval();
            } else if (previewCenter != null && boundViewState != null && !boundViewState.previewVisible) {
                centerOn(previewCenter);
                previewCenter = null;
            }
        }
    }

    public boolean isTouchInContentArea(float x, float y) {
        return x >= TIME_AXIS_WIDTH_PX
                && x <= getWidth() - PADDING_RIGHT_PX
                && y <= spectrogramPlotBottomYpx(getHeight())
                && y >= PADDING_TOP_PX;
    }

    // Keep edits separate from the committed selection until ACTION_UP. Paging,
    // a second finger, and an interrupted gesture must never export a draft.
    private SpectrogramSlice slice;
    private boolean armed, movedHandle, edgeScheduled;
    private int traceFirst = -1, traceLast;
    private float dragY, grabOffset;
    private long consumedDown = -1;
    private final Runnable hold = () -> beginSlice(true);
    private final Runnable edgeScroll = new Runnable() {
        @Override public void run() {
            edgeScheduled = false;
            if (slice == null || !drawableWindow || previewLine != 0) return;
            int margin = dpToPx(18);
            float distance = dragY < PADDING_TOP_PX + margin ? dragY - PADDING_TOP_PX - margin
                    : Math.max(0, dragY - spectrogramPlotBottomYpx(getHeight()) + margin);
            if (distance == 0 || distance < 0 && snapshot.globalRow(visibleStartRow) == 0
                    || distance > 0 && snapshot.globalRow(visibleEndRow) == snapshot.totalRows() - 1) return;
            int speed = Math.max(1, Math.min(dpToPx(8), Math.round(Math.abs(distance) / 5)));
            scrollTime(distance < 0 ? -speed : speed);
            moveSlice();
        }
    };

    boolean sliceArmed() { return armed; }
    boolean pickingBackground() { return pickingBackground; }
    boolean drawingSlice() { return slice != null; }
    boolean consumedSliceTouch(MotionEvent e) { return consumedDown == e.getDownTime(); }
    boolean sliceTarget(MotionEvent e) {
        if (armed || e.getX() < TIME_AXIS_WIDTH_PX || ratePlot.contains(e.getX(), e.getY())) return true;
        int h = pickNearestHandle(e.getX(), e.getY());
        return h == HANDLE_FG_LEFT || h == HANDLE_FG_RIGHT || h == HANDLE_BG_LEFT || h == HANDLE_BG_RIGHT;
    }

    void armSlice(boolean background) {
        if (snapshot == null || snapshot.source == null || previewLine != 0) return;
        stopMotion();
        if (stateChangedListener != null) stateChangedListener.onStopPan();
        pickingBackground = background;
        armed = true;
        sliceChanged();
    }

    void cancelSlice() {
        removeCallbacks(hold);
        removeCallbacks(edgeScroll);
        edgeScheduled = false;
        if (slice == null && !armed) return;
        if (slice != null && stateChangedListener != null) stateChangedListener.onStopPan();
        slice = null;
        armed = false;
        pickingBackground = false;
        sliceChanged();
    }

    private void sliceChanged() {
        if (slice == null) invalidate();
        else super.invalidate(); // Only the handles changed.
        if (stateChangedListener != null) stateChangedListener.onSliceChanged();
    }

    long sliceFirst() {
        return regionEdge(false, true);
    }

    long sliceLast() {
        return regionEdge(false, false);
    }

    long regionEdge(boolean bg, boolean first) {
        if (slice != null && bg == pickingBackground) return first ? slice.first : slice.last;
        if (snapshot == null || boundViewState == null || (bg
                ? !boundViewState.bgSelected || !backgroundHandlesVisible : !boundViewState.fgSelected)) return -1;
        long a = snapshot.globalRow(bg ? bgLeftHandleRow : fgLeftHandleRow);
        long b = snapshot.globalRow(bg ? bgRightHandleRow : fgRightHandleRow);
        return first ? Math.min(a, b) : Math.max(a, b);
    }

    long sliceTime(long global, boolean start) {
        SelectionBound row = snapshot.atRow(global);
        return row == null ? 0 : segmentsData.get(row.segmentIndex).boundaryTime(row.rowIndex, start);
    }

    private long downTime;
    private void beginSlice(boolean vibrate) {
        if (snapshot == null || snapshot.source == null || previewLine != 0 || !drawableWindow) return;
        SelectionBound row = rowAt(lastTouchY);
        if (row == null) return;
        stopMotion();
        if (stateChangedListener != null) stateChangedListener.onStopPan();
        consumedDown = downTime;
        armed = false;
        dragY = lastTouchY;
        grabOffset = 0;
        slice = new SpectrogramSlice(snapshot.globalRow(row), snapshot.globalRow(ceilBoundToRowBinEnd(row)), true, false);
        traceFirst = -1;
        if (!pickingBackground && boundViewState.bgSelected && backgroundHandlesVisible) {
            int start = channelBinAt(lastTouchX) * channelBinning;
            AtomSpectraSpectrogramData.SegmentData s = segmentsData.get(row.segmentIndex);
            int size = s.getSpectrogram().get(s.stored(row.rowIndex)).length;
            if (start >= 0 && start < size) {
                traceFirst = start == 0 ? 0 : snapshot.originalChannel(row.segmentIndex, row.rowIndex, start-1)+1;
                traceLast = snapshot.originalChannel(row.segmentIndex, row.rowIndex, start+channelBinning-1);
                if (boundViewState.hideLast && traceLast > 0 && start+channelBinning >= size) traceLast--;
            }
        }
        if (vibrate) performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        sliceChanged();
    }

    private void dragSliceTo(float y) {
        // A fast drag can cross the threshold on UP without an intermediate MOVE.
        if (!slice.creating && !movedHandle && Math.abs(y - lastTouchY)
                < android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop()) return;
        movedHandle = true;
        dragY = y + grabOffset;
        moveSlice();
    }

    private void moveSlice() {
        SelectionBound row = touchYToBinStartRow(dragY);
        if (row == null) return;
        long first = slice.first, last = slice.last;
        slice.move(snapshot.globalRow(row), snapshot.globalRow(ceilBoundToRowBinEnd(row)));
        if (first != slice.first || last != slice.last) sliceChanged();
        // Frequent MOVE events must not continually postpone the next scroll frame.
        if (!edgeScheduled && (dragY < PADDING_TOP_PX + dpToPx(18)
                || dragY > spectrogramPlotBottomYpx(getHeight()) - dpToPx(18))) {
            edgeScheduled = true;
            postOnAnimation(edgeScroll);
        }
    }

    private void finishSlice() {
        boolean describeBand = slice.creating && !pickingBackground && traceFirst >= 0 && traceLast >= traceFirst;
        removeCallbacks(edgeScroll);
        edgeScheduled = false;
        if (stateChangedListener != null) stateChangedListener.onStopPan();
        SelectionBound start = snapshot.project(slice.first), end = snapshot.project(slice.last);
        slice = null;
        armed = false;
        if (start != null && end != null) {
            if (pickingBackground) {
                if (!boundViewState.backgroundVisible)
                    boundViewState.setBackgroundVisible(true, PrefHelper.getASSharedPreferences(getContext()));
                bgLeftHandleRow = start;
                bgRightHandleRow = end;
            } else {
                fgLeftHandleRow = start;
                fgRightHandleRow = end;
            }
            boundViewState.selectRegion(pickingBackground);
            pickingBackground = false;
            syncSelectionToViewState();
            if (stateChangedListener != null) stateChangedListener.onRowSelectionChanged();
            if (describeBand && stateChangedListener != null) stateChangedListener.onBandSelection(traceFirst, traceLast);
        } else pickingBackground = false;
        sliceChanged();
    }


    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) {
            ignoreGestureTail = false;
            zoomFade.clear();
        }
        if (ignoreGestureTail) return true;
        if (action != MotionEvent.ACTION_MOVE) removeCallbacks(hold);
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) cancelSlice();
        if (draggingSelectionHandle != HANDLE_NONE && (action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_DOWN
                || !handleRecordingId.equals(boundViewState.recordingId))) {
            draggingSelectionHandle = HANDLE_NONE;
            restoreHandles();
            updateViewport();
            invalidate();
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_CANCEL) {
                ignoreGestureTail = true;
                return true;
            }
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_DOWN && (pinchFactor != 1 || pinching)) {
            if (!pinching && stateChangedListener != null) stateChangedListener.onStopPan();
            endPinch();
        }
        // A third contact can replace either finger. A collapsed plot or a page preview
        // can consume the two-finger release. Discard the gesture until the next DOWN.
        if (pinching && (event.getPointerCount() > 2 || !drawableWindow || previewLine != 0)) {
            endPinch();
            ignoreGestureTail = true;
            return true;
        }
        if (previewLine != 0) return true;
        if (ratePlot.touch(event)) return true;
        if (segmentsBinData == null || segmentsBinData.isEmpty()) {
            return super.onTouchEvent(event);
        }

        if (drawableWindow && snapshot != null && snapshot.source != null) {
            if (action == MotionEvent.ACTION_POINTER_DOWN && event.getPointerCount() == 2) {
                beginPinch(event);
                return true;
            }
            if (pinching) {
                if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 2) movePinch(event);
                if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerCount() == 2) {
                    movePinch(event);
                    ignoreGestureTail = true;
                    finishPinch();
                }
                return true;
            }
        }
        if (velocity != null) velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downTime = event.getDownTime();
                isDragging = lockVerticalMove = lockHorizontalMove = false;
                draggingSelectionHandle = HANDLE_NONE;
                if (stateChangedListener != null && (!inertia.isFinished() || deferredFling != 0))
                    stateChangedListener.onStopPan();
                stopMotion();
                lastTouchY = event.getY();
                lastTouchX = event.getX();
                downX = lastTouchX;
                downY = lastTouchY;
                movedSinceDown = false;
                chartGesture = ratePlot.contains(downX, downY);
                if (armed && isTouchInContentArea(lastTouchX, lastTouchY)) {
                    consumedDown = downTime;
                    beginSlice(false);
                    return true;
                }

                // hit-test all handles with a single 2D distance metric and grab the nearest,
                // so a selection handle clamped near the color bar isn't stolen by it
                int hitHandle = chartGesture || lastTouchX < TIME_AXIS_WIDTH_PX ? HANDLE_NONE : pickNearestHandle(lastTouchX, lastTouchY);
                if (hitHandle != HANDLE_NONE && stateChangedListener != null) stateChangedListener.onStopPan();
                if (hitHandle != HANDLE_NONE) {
                    if (snapshot.source != null) {
                        armed = false;
                        boolean start = isLeftHandle(hitHandle);
                        pickingBackground = hitHandle == HANDLE_BG_LEFT || hitHandle == HANDLE_BG_RIGHT;
                        consumedDown = downTime;
                        slice = new SpectrogramSlice(regionEdge(pickingBackground, true),
                                regionEdge(pickingBackground, false), false, start);
                        movedHandle = false;
                        grabOffset = sliceY(start ? slice.first : slice.last, start) - lastTouchY;
                        if (!start) grabOffset -= 1;
                        sliceChanged();
                        return true;
                    }
                    draggingSelectionHandle = hitHandle;
                    handleRecordingId = boundViewState.recordingId;
                    movedHandle = false;
                    return true;
                }

                velocity = android.view.VelocityTracker.obtain();
                velocity.addMovement(event);
                if (snapshot.source != null && isTouchInContentArea(lastTouchX, lastTouchY)
                        && rowAt(lastTouchY) != null) postDelayed(hold, 350);
                // The axis chooses a direction, but a tap must still stay inside touch slop.
                lockHorizontalMove = chartGesture || lastTouchX < TIME_AXIS_WIDTH_PX;
                lockVerticalMove = !lockHorizontalMove && lastTouchY >= spectrogramPlotBottomYpx(getHeight());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                stopMotion();
                isDragging = false;
                draggingSelectionHandle = HANDLE_NONE;
                lockHorizontalMove = lockVerticalMove = false;
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                int remaining = event.getActionIndex() == 0 ? 1 : 0;
                lastTouchX = event.getX(remaining);
                lastTouchY = event.getY(remaining);
                return true;
            case MotionEvent.ACTION_MOVE:
                movedSinceDown |= Math.hypot(event.getX()-downX, event.getY()-downY)
                        >= android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if (slice != null) {
                    dragSliceTo(event.getY());
                    return true;
                }
                // selection
                if (draggingSelectionHandle != HANDLE_NONE) {
                    previewLiveHandle(event.getY());
                    return true;
                }

                if (event.getPointerCount() == 1) panTo(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (action == MotionEvent.ACTION_UP && stateChangedListener != null && isTapRelease(event)) {
                    if (chartGesture) {
                        SelectionBound row = rowAt(downY);
                        if (row != null && !holdingDifference()) ratePlot.inspect(downX, downY, event.getEventTime() - downTime
                                        >= android.view.ViewConfiguration.getLongPressTimeout(),
                                displayFrame, virtualRowsMeta[virtualIndex(row)], row, sliceTime(snapshot.globalRow(row), true));
                    } else if (downX < TIME_AXIS_WIDTH_PX && downY < spectrogramPlotBottomYpx(getHeight())) {
                        stateChangedListener.onTimeAxisTap(downX, downY);
                    } else if (downX >= TIME_AXIS_WIDTH_PX && downY >= spectrogramPlotBottomYpx(getHeight())) {
                        stateChangedListener.onEnergyAxisTap();
                    }
                }
                if (slice != null) {
                    dragSliceTo(event.getY());
                    finishSlice();
                    return true;
                }
                if (draggingSelectionHandle != HANDLE_NONE) {
                    previewLiveHandle(event.getY());
                    draggingSelectionHandle = HANDLE_NONE;
                    if (!movedHandle) return true;
                    syncSelectionToViewState();
                    if (stateChangedListener != null) {
                        stateChangedListener.onRowSelectionChanged();
                    }
                    return true;
                }
                // The final sample can be the only one outside touch slop.
                if (action == MotionEvent.ACTION_UP && velocity != null)
                    panTo(event.getX(), event.getY());
                if (action == MotionEvent.ACTION_UP && isDragging && lockHorizontalMove && velocity != null) {
                    velocity.computeCurrentVelocity(1000,
                            android.view.ViewConfiguration.get(getContext()).getScaledMaximumFlingVelocity());
                    int speed = Math.round(-velocity.getYVelocity());
                    // Deliberate fast flicks coast. Slow measurements stop at the finger.
                    if (Math.abs(speed) > Math.max(dpToPx(900), android.view.ViewConfiguration
                            .get(getContext()).getScaledMinimumFlingVelocity())) {
                        flingY = 0;
                        inertia.fling(0, 0, 0, speed, 0, 0, -getHeight() * 2, getHeight() * 2);
                        postInvalidateOnAnimation();
                    }
                }
                if (velocity != null) velocity.recycle();
                velocity = null;
                isDragging = false;
                lockHorizontalMove = false;
                lockVerticalMove = false;
                return true;
        }
        return super.onTouchEvent(event);
    }

    boolean isTapRelease(MotionEvent event) {
        return !movedSinceDown && Math.hypot(event.getX() - downX, event.getY() - downY)
                < android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
    }

    private void panTo(float x, float y) {
        float dx = lockHorizontalMove ? 0 : lastTouchX - x;
        float dy = lockVerticalMove ? 0 : lastTouchY - y;
        if (!isDragging) {
            if (Math.hypot(dx, dy) < android.view.ViewConfiguration
                    .get(getContext()).getScaledTouchSlop()) return;
            isDragging = true;
            lockHorizontalMove = Math.abs(dy) >= Math.abs(dx);
            lockVerticalMove = !lockHorizontalMove;
            removeCallbacks(hold);
        }
        if (lockHorizontalMove) {
            int pixels = Math.round(dy);
            if (pixels == 0) return;
            lastTouchY -= pixels;
            scrollTime(pixels);
        } else {
            int pixels = Math.round(dx);
            if (pixels == 0) return;
            boundViewState.energyRequest = null;
            horizontalOffsetPx += pixels;
            lastTouchX -= pixels;
            updateViewport();
            invalidate();
        }
    }

    // hit-tests every draggable handle (selection grips + color bar min/max) with the same
    // 2D distance metric and returns the nearest within HANDLE_TOUCH_RADIUS_PX, or HANDLE_NONE.
    private int pickNearestHandle(float x, float y) {
        int viewWidth = getWidth();
        float bestDistSq = HANDLE_TOUCH_RADIUS_PX * HANDLE_TOUCH_RADIUS_PX;
        int bestHandle = HANDLE_NONE;

        // Use the rendered centre. An off-screen endpoint must not steal a swipe.
        if (!armed && boundViewState != null && (boundViewState.fgSelected || boundViewState.bgSelected)
                && visibleStartRow != null && visibleEndRow != null && POINT_SIZE_PX > 0) {
            int[] handles = backgroundHandlesVisible
                    ? new int[]{HANDLE_FG_LEFT, HANDLE_BG_LEFT, HANDLE_FG_RIGHT, HANDLE_BG_RIGHT}
                    : new int[]{HANDLE_FG_LEFT, HANDLE_FG_RIGHT};
            for (int handle : handles) {
                boolean background = handle == HANDLE_BG_LEFT || handle == HANDLE_BG_RIGHT;
                if (background ? !boundViewState.bgSelected : !boundViewState.fgSelected) continue;
                SelectionBound row = getRowForSelectionHandle(handle);
                if (row == null) continue;

                float apexX = gripX(isLeftHandle(handle), background);
                float apexY = gripY(rowToViewportYpx(row));
                if (snapshot.source != null) {
                    boolean start = isLeftHandle(handle);
                    apexY = sliceY(regionEdge(background, start), start);
                    if (!inPlot(apexY)) continue;
                    apexY = gripY(apexY);
                }
                float dx = x - apexX;
                float dy = y - apexY;
                float distSq = dx * dx + dy * dy;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    bestHandle = handle;
                }
            }
        }

        return bestHandle;
    }

    private boolean isLeftHandle(int handle) {
        return handle == HANDLE_BG_LEFT || handle == HANDLE_FG_LEFT;
    }

    private SelectionBound getRowForSelectionHandle(int handle) {
        switch (handle) {
            case HANDLE_BG_LEFT:
                return bgLeftHandleRow;
            case HANDLE_BG_RIGHT:
                return bgRightHandleRow;
            case HANDLE_FG_LEFT:
                return fgLeftHandleRow;
            case HANDLE_FG_RIGHT:
                return fgRightHandleRow;
            default:
                return null;
        }
    }

    // The view previews a drag. Only release publishes the pair to the saved selection.
    private void previewLiveHandle(float y) {
        if (!movedHandle && Math.abs(y - downY)
                < android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop()) return;
        movedHandle = true;
        restoreHandles();
        SelectionBound row = touchYToBinStartRow(y);
        if (row != null && y != downY) setSelectionHandleRow(draggingSelectionHandle, row);
        updateViewport();
        invalidate();
    }

    private void setSelectionHandleRow(int handle, SelectionBound row) {
        boolean background = handle == HANDLE_BG_LEFT || handle == HANDLE_BG_RIGHT;
        switch (handle) {
            case HANDLE_BG_LEFT:
                bgLeftHandleRow = row;
                break;
            case HANDLE_BG_RIGHT:
                bgRightHandleRow = row;
                break;
            case HANDLE_FG_LEFT:
                fgLeftHandleRow = row;
                break;
            case HANDLE_FG_RIGHT:
                fgRightHandleRow = row;
                break;
        }

        alignSelection(background);
    }

    private void pinHandles() {
        if (snapshot.source == null || boundViewState == null) return;
        boundViewState.pin(snapshot);
        restoreHandles();
    }

    private void restoreHandles() {
        bgLeftHandleRow = boundViewState.bgLeftBound;
        bgRightHandleRow = boundViewState.bgRightBound;
        fgLeftHandleRow = boundViewState.fgLeftBound;
        fgRightHandleRow = boundViewState.fgRightBound;
    }

    private void applyViewportFromViewState(SpectrogramUIViewState viewState) {
        colorBarMinFraction = viewState.colorBarMinFraction;
        colorBarMaxFraction = viewState.colorBarMaxFraction;
        verticalOffsetPx = viewState.verticalOffsetPx;
        horizontalOffsetPx = viewState.horizontalOffsetPx;
        autoScroll = viewState.autoScroll;
    }

    private void syncViewportToViewState() {
        if (boundViewState == null) {
            return;
        }
        boundViewState.colorBarMinFraction = colorBarMinFraction;
        boundViewState.colorBarMaxFraction = colorBarMaxFraction;
        boundViewState.verticalOffsetPx = verticalOffsetPx;
        boundViewState.horizontalOffsetPx = horizontalOffsetPx;
        boundViewState.autoScroll = autoScroll;
    }

    private void syncSelectionToViewState() {
        if (boundViewState == null) {
            return;
        }
        boundViewState.setSelection(bgLeftHandleRow, bgRightHandleRow, fgLeftHandleRow, fgRightHandleRow);
    }

    // Only the edited pair may expand to whole bins. The other selection can
    // legitimately end at a partial bin from an earlier page.
    void alignSelection(boolean background) {
        SelectionBound left = background ? bgLeftHandleRow : fgLeftHandleRow;
        SelectionBound right = background ? bgRightHandleRow : fgRightHandleRow;
        boolean forward = snapshot.globalRow(left) <= snapshot.globalRow(right);
        if (!snapshot.outside(left)) left = forward ? floorBoundToRowBinStart(left) : ceilBoundToRowBinEnd(left);
        if (!snapshot.outside(right)) right = forward ? ceilBoundToRowBinEnd(right) : floorBoundToRowBinStart(right);
        if (background) {
            bgLeftHandleRow = left;
            bgRightHandleRow = right;
        } else {
            fgLeftHandleRow = left;
            fgRightHandleRow = right;
        }
    }

    // Hit testing, axes, gaps and handles use the same pixel offset as the raster.
    private int intervalLines() {
        if (boundViewState == null || boundViewState.fitTime || boundViewState.intervalBin != spectrumBinning
                || previewLine != 0 || virtualRowsMeta == null) return 0;
        if (boundViewState.pinchBin > 0) {
            if (snapshot == null || snapshot.rowCount() != snapshot.totalRows()) return 0;
            int lines = Math.round(linesPerScreen() * (float) boundViewState.pinchBin / spectrumBinning);
            return Math.min(Math.max(1, lines), virtualRowsMeta.length);
        }
        // The viewport capacity may exceed the number of rows already recorded.
        return Math.min(boundViewState.intervalLines, shortRecording() ? linesPerScreen() : virtualRowsMeta.length);
    }

    private float displayOffset() {
        return gapRowsBefore == null && intervalLines() > 0
                ? verticalOffsetPx * (displayLineHeight / lineHeight) : verticalOffsetPx;
    }

    private int snappedVerticalOffsetPx() {
        return Math.round(Float.isNaN(projectedOffset) ? displayOffset() : projectedOffset);
    }

    int spectrogramPlotHeightPx(int viewHeight) {
        return viewHeight - CHANNEL_AXIS_HEIGHT_PX - PADDING_TOP_PX;
    }

    private int spectrogramPlotBottomYpx(int viewHeight) {
        return PADDING_TOP_PX + spectrogramPlotHeightPx(viewHeight);
    }

    private int energyAxisBaselineYpx(int viewHeight) {
        return spectrogramPlotBottomYpx(viewHeight);
    }

    private float axisLabelYpx(float axisBaselineY) {
        return axisBaselineY + TEXT_FONT_SIZE_PX + dpToPx(3);
    }

    private int virtualIndex(SelectionBound row) {
        // The preceding gap ends at the first row of this segment.
        int bin = segmentsData.get(row.segmentIndex).timeBin(row.rowIndex, spectrumBinning);
        int virtualRowIndex = Math.max(0, Math.min(segmentsBinData.get(row.segmentIndex).size() - 1, bin));
        return row.segmentIndex == 0 ? virtualRowIndex : gapsMeta.get(row.segmentIndex - 1).nextRow + virtualRowIndex;
    }

    int plotLeft() { return TIME_AXIS_WIDTH_PX; }

    float probeY(long index) {
        if (!drawableWindow || index < snapshot.globalRow(visibleStartRow)
                || index > snapshot.globalRow(visibleEndRow)) return -1;
        SelectionBound row = snapshot.atRow(index);
        return row == null ? -1 : rowToViewportYpx(row);
    }

    private float rowToViewportYpx(SelectionBound row) {
        float y = PADDING_TOP_PX + timeY(virtualIndex(row) + .5f) - snappedVerticalOffsetPx();
        if (y < PADDING_TOP_PX) {
            y = PADDING_TOP_PX;
        }

        int plotBottomY = spectrogramPlotBottomYpx(getHeight());
        if (y > plotBottomY) {
            y = plotBottomY;
        }

        return y;
    }

    // always selects bin start for row index within a segment
    private SelectionBound touchYToBinStartRow(float y) {
        if (visibleStartRow == null || visibleEndRow == null) return null;
        if (lineHeight <= 0) {
            AtomSpectraLog.error(getContext(), LogTag.SPECTROGRAM_VIEW, "Cannot render spectrogram: point size is zero");
            return visibleStartRow;
        }

        float virtualRowPx = y - PADDING_TOP_PX + snappedVerticalOffsetPx();
        int virtualRowIndex = (int) timeIndex(virtualRowPx);
        virtualRowIndex = Constants.MinMax(virtualRowIndex, 0, virtualRowsMeta.length - 1);
        VirtualRowMeta selectionCandidate = virtualRowsMeta[virtualRowIndex];
        if (selectionCandidate.gapIndex >= 0) {
            // Touch landed in a gap band between two segments. Snap to whichever
            // adjacent segment row is nearer, rather than always the previous one.
            int prevIndex = virtualRowIndex;
            while (prevIndex > 0) {
                prevIndex--;
                if (virtualRowsMeta[prevIndex].segmentIndex >= 0) {
                    break;
                }
            }
            boolean prevIsSegment = virtualRowsMeta[prevIndex].segmentIndex >= 0;

            int nextIndex = virtualRowIndex;
            while (nextIndex < virtualRowsMeta.length - 1) {
                nextIndex++;
                if (virtualRowsMeta[nextIndex].segmentIndex >= 0) {
                    break;
                }
            }
            boolean nextIsSegment = virtualRowsMeta[nextIndex].segmentIndex >= 0;

            if (prevIsSegment && nextIsSegment) {
                virtualRowIndex = (virtualRowIndex - prevIndex) <= (nextIndex - virtualRowIndex) ? prevIndex : nextIndex;
            } else if (prevIsSegment) {
                virtualRowIndex = prevIndex;
            } else {
                virtualRowIndex = nextIndex;
            }
            selectionCandidate = virtualRowsMeta[virtualRowIndex];
        }

        if (selectionCandidate.segmentIndex != -1) {
            int rowIndex = timeBinStart(selectionCandidate);
            SelectionBound candidateBound = new SelectionBound(selectionCandidate.segmentIndex, rowIndex);

            // clamp to visible area
            if (candidateBound.compareTo(visibleStartRow) < 0) {
                return visibleStartRow;
            }
            if (candidateBound.compareTo(visibleEndRow) > 0) {
                return floorBoundToRowBinStart(visibleEndRow);
            }

            return candidateBound;
        } else {
            // TODO: log? it is quite unexpected to get here
            AtomSpectraLog.detail(getContext(), LogTag.SPECTROGRAM_VIEW, "touchYToBinStartRow failed to find segment");
            return null;
        }
    }

    public void setRecordingState(boolean recording, int intervalSeconds) {
        setRecordingState(recording, intervalSeconds, false);
    }

    void setRecordingState(boolean recording, int intervalSeconds, boolean failed) {
        if (spectrumRecording == recording && recordingIntervalSeconds == intervalSeconds
                && recordingFailed == failed && !statusLabel.isEmpty()) {
            return;
        }
        spectrumRecording = recording;
        recordingIntervalSeconds = intervalSeconds;
        recordingFailed = failed;
        statusLabel = failed ? getResources().getString(R.string.delta_failed_short)
                : intervalSeconds <= 0 ? getResources().getString(R.string.spectrogram_delta_off)
                : getResources().getString(R.string.spectrogram_delta_interval, intervalSeconds);
        invalidate();
    }

    // viewState selection must already be shifted to the snapshot (see Snapshot.getSelectionShifts)
    public void renderSpectrogram(AtomSpectraSpectrogramData.Snapshot snapshot, SpectrogramUIViewState viewState, boolean scrollToBottom) {
        renderSpectrogram(snapshot, viewState, scrollToBottom, null, 0, null);
    }

    void renderSpectrogram(AtomSpectraSpectrogramData.Snapshot snapshot, SpectrogramUIViewState viewState,
                            boolean scrollToBottom, SelectionBound pageCenter, int carry, TimeAnchor point) {
        footerDirty = true;
        int nextChannels = viewState.fitChannels ? 1 : viewState.getCbin(getResources().getConfiguration().orientation);
        boolean reset = this.snapshot == null || this.snapshot.source != snapshot.source || snapshot.rowCount() == 0;
        boolean regroup = viewState.sbin != spectrumBinning || viewState.fitChannels != fitChannels
                || nextChannels != channelBinning;
        if (this.snapshot != null && (reset || spectrumBinning != viewState.sbin)) cancelSlice();
        if (draggingSelectionHandle != HANDLE_NONE && (reset || boundViewState != viewState
                || spectrumBinning != viewState.sbin || !handleRecordingId.equals(viewState.recordingId))) {
            draggingSelectionHandle = HANDLE_NONE;
            ignoreGestureTail = true;
        }
        int formerLines = selectionLines;
        // A held page gets a new total on each append, but keeps the same immutable rows.
        boolean pageChanged = snapshot.getSegments() != segmentsData;
        if (reset) {
            zoomFade.clear();
            // The fingers can be over unloaded rows, with no row anchor to invalidate.
            if (pinching) {
                endPinch();
                ignoreGestureTail = true;
            }
        } else if (regroup) zoomFade.commit();
        else if (pageChanged && !pinching) zoomFade.clear();
        if (reset || regroup || pageChanged && snapshot.source == null
                || displayFrame != null && displayFrame.projection != viewState.projection) ratePlot.clearPoint();
        if (pageChanged || viewState.sbin != spectrumBinning) previewCenter = null;
        if (pageChanged || !viewState.previewVisible || !viewState.fgSelected && !viewState.bgSelected)
            selectionLines = 0;
        boolean layoutChanged = formerLines != selectionLines || viewState.sbin != this.spectrumBinning || viewState.compactGaps != this.compactGaps;
        boolean liveGrowth = snapshot.source != null && snapshot.source.live && this.snapshot != null
                && this.snapshot.source == snapshot.source && snapshot.totalRows() > this.snapshot.totalRows();
        boolean pinToBottom = scrollToBottom || (viewState.autoScroll && (layoutChanged || spectrumRecording || liveGrowth));
        SelectionBound viewportCenterAnchor = layoutChanged && !pinToBottom && pageCenter == null
                ? captureViewportCenterAnchor() : null;
        this.snapshot = snapshot;
        this.segmentsData = snapshot.getSegments();
        int snapshotRowCount = snapshot.rowCount();
        {
            this.rowCount = snapshotRowCount;
            this.rowCountLabel = getResources().getString(R.string.spectrogram_row_count, snapshot.totalRows());
        }
        this.boundViewState = viewState;
        this.backgroundHandlesVisible = viewState.backgroundVisible;
        TIME_AXIS_WIDTH_PX = dpToPx(TIME_AXIS_WIDTH_DP);
        measureCharts();
        applyViewportFromViewState(viewState);

        int spectrumBinning = viewState.sbin;
        int channelBinning = nextChannels;
        String scale = viewState.scale;
        String palette = viewState.palette;
        SelectionBound bgLeftBound = viewState.bgLeftBound;
        SelectionBound fgLeftBound = viewState.fgLeftBound;

        // Treat "no delta rows yet" the same as "no segments": a segment can exist with a base
        // spectrum but zero rows (recording just started). In that case the caller passes null
        // bounds, so we must not fall through to the handle logic. See AtomSpectraSpectrogram
        // .updateSpectrogram, which keys emptiness off the snapshot's total row count, not segment count.
        boolean hasRows = snapshotRowCount > 0;
        restoreHandles();
        if (!hasRows) {
            displayFrame = null;
            maximumKnown = false;
            raster = null;
            tiles.evictAll();
            reportedPage = null;
            visibleStartRow = visibleEndRow = null;
            this.channelBinning = channelBinning;
            this.scale = scale;
            this.palette = palette;
            this.segmentsBinData = new ArrayList<>();
            this.gapsMeta = new ArrayList<>();
            this.virtualRowsMeta = new VirtualRowMeta[0];
            gapRowsBefore = null;
            this.updateViewport();
            syncViewportToViewState();
            this.invalidate();
            return;
        }

        // Spectrum binning is any integer in 1..SpectrogramUIViewState.MAX_SBIN; the last bin of a segment may be partial.
        this.spectrumBinning = spectrumBinning;
        this.compactGaps = viewState.compactGaps;
        this.channelBinning = channelBinning;
        this.fitChannels = viewState.fitChannels;
        this.scale = scale;
        this.palette = palette;

        // Re-rendering a page (or rotating) must not widen a partial selection.
        if (viewState.selectionBinning != spectrumBinning) {
            if (bgLeftBound.recording == null) alignSelection(true);
            if (fgLeftBound.recording == null) alignSelection(false);
            viewState.selectionBinning = spectrumBinning;
        }
        syncSelectionToViewState();
        pinHandles();

        // The old baseline is already detached. Keep only the last painted frame
        // on the same grid until its replacement arrives, with the new handles.
        if (!reset && !pageChanged && !regroup && !layoutChanged && holdingDifference()
                && displayFrame.hideLast == viewState.hideLast && pageCenter == null && point == null
                && !pinToBottom) {
            updateViewport();
            invalidate();
            return;
        }
        SpectrogramFrame frame = snapshot.frame(channelBinning, spectrumBinning);
        // Frame identity fixes all segment rows, devices and calibrations. Gap
        // heights depend only on those, compactGaps and this view's fixed metrics.
        boolean sameGrid = displayFrame == frame && !layoutChanged;
        if (!sameGrid) maximumKnown = false;
        displayFrame = frame;
        signed = frame.projection.difference();
        this.segmentsBinData = frame.segments;
        if (viewState.colorCeiling <= 0 && frame.max > 0) {
            viewState.colorCeiling = frame.max;
            viewState.colorFirst = snapshot.firstRow();
            viewState.colorLast = snapshot.firstRow() + snapshot.rowCount() - 1;
        }
        this.spectrogramMaxCps = viewState.colorCeiling;

        if (!sameGrid) buildVirtualRows();
        // A live append can evict the first row or complete the group under
        // the fingers. Reproject the original source position on the new grid.
        if (pinching && pinchStart != null && !sameGrid) {
            SelectionBound pivot = snapshot.atRow(pinchStart.row);
            if (pivot == null) endPinch();
            else pinchIndex = indexOfPoint(pivot, pinchStart);
        }

        double oldMin = minValue, oldMax = maxValue;
        updateColorBounds();
        if (!sameGrid || oldMin != minValue || oldMax != maxValue
                || !scale.equals(lutScale) || !(signed ? "signed" : palette).equals(lutPalette))
            buildColorLut();
        if (frame.raster != null && frame.raster.style.matches(colorLut, minValue, colorLutInvRange))
            raster = frame.raster;

        if (pageCenter != null) {
            restoreViewportCenter(pageCenter);
            verticalOffsetPx += carry;
        } else if (pinToBottom && viewState.pinchOffset != 0 && !layoutChanged && !reset
                && snapshot.source != null && snapshot.source.live) {
            // Only consume the top margin as new rows reach the bottom.
            // An unrelated repaint must not move the anchored short recording.
            int capacity = intervalLines();
            if (capacity == 0) capacity = linesPerScreen();
            int bottom = gapRowsBefore == null ? (virtualRowsMeta.length - capacity) * lineHeight
                    : Math.round(timeY(virtualRowsMeta.length)) - spectrogramPlotHeightPx(getHeight());
            verticalOffsetPx = Math.max(verticalOffsetPx, bottom);
        } else if (pinToBottom) {
            // updateViewport computes the actual limit, including stretched time intervals.
            verticalOffsetPx = Integer.MAX_VALUE;
        } else if (viewportCenterAnchor != null) {
            restoreViewportCenter(viewportCenterAnchor);
        }

        updateViewport(point);
        syncViewportToViewState();
        // An appended row can complete the selected group or enable its next arrow.
        if (liveGrowth || pageChanged) ratePlot.refreshCell();
        this.invalidate();
    }

    private void buildVirtualRows() {
        // A single segment has no gaps. Its local indices are identical across pages.
        if (segmentsData.size() == 1) {
            gapRowsBefore = null;
            int count = segmentsBinData.get(0).size();
            if (gapsMeta == null || !gapsMeta.isEmpty()) {
                gapsMeta = new ArrayList<>();
                virtualRowsMeta = null;
            }
            int old = virtualRowsMeta == null ? 0 : virtualRowsMeta.length;
            if (old != count) {
                virtualRowsMeta = old == 0 ? new VirtualRowMeta[count]
                        : java.util.Arrays.copyOf(virtualRowsMeta, count);
                for (int i = old; i < count; i++) virtualRowsMeta[i] = new VirtualRowMeta(0, i);
            }
            return;
        }
        AtomSpectraSpectrogramData.SegmentData previousSegment = null;
        ArrayList<VirtualRowMeta> virtualRows = new ArrayList<>();
        this.gapsMeta = new ArrayList<>(this.segmentsData.size() - 1);
        for (int s = 0; s < this.segmentsData.size(); s++) {
            AtomSpectraSpectrogramData.SegmentData segment = this.segmentsData.get(s);
            if (previousSegment != null) {
                // insert gap to virtual rows
                long gapStart = previousSegment.getEndTime();
                long gapEnd = segment.getStartTime();
                if (gapEnd == 0 && segment.getRowCount() > 0) gapEnd = segment.boundaryTime(0, true);
                long gapMillis = gapStart == 0 || gapEnd == 0 ? -1 : Math.max(0, gapEnd - gapStart);
                SegmentMismatch mismatch = classifySegmentMismatch(s - 1, s);
                String durationLabel = gapMillis < 0 ? getResources().getString(R.string.gap_unknown)
                        : getResources().getString(R.string.spectrogram_gap_label, formatGapDuration(gapMillis));
                int rowsToAdd = gapBandHeightRows(mismatch != SegmentMismatch.NONE);
                GapMeta gap = new GapMeta(virtualRows.size(), rowsToAdd, durationLabel, mismatch);
                this.gapsMeta.add(gap);
                while (rowsToAdd > 0) {
                    virtualRows.add(new VirtualRowMeta(this.gapsMeta.size() - 1));
                    rowsToAdd--;
                }
            }

            int segmentSize = segmentsBinData.get(s).size();
            for (int bin = 0; bin < segmentSize; bin++) virtualRows.add(new VirtualRowMeta(s, bin));
            previousSegment = segment;
        }
        this.virtualRowsMeta = virtualRows.toArray(new VirtualRowMeta[0]);
        gapRowsBefore = new int[virtualRowsMeta.length + 1];
        for (int i = 0; i < virtualRowsMeta.length; i++)
            gapRowsBefore[i + 1] = gapRowsBefore[i] + (virtualRowsMeta[i].gapIndex >= 0 ? 1 : 0);
    }

    // Rebinning only columns of this same snapshot preserves all row indices,
    // timestamps, gaps, slice bounds and the current colour scale.
    void applyChannelFrame(SpectrogramFrame frame, boolean fit) {
        if (displayFrame != null && displayFrame.projection != frame.projection) {
            // A replacement baseline can still be loading. The installed frame
            // needs its own palette and limits, not the held frame's signed LUT.
            renderSpectrogram(snapshot, boundViewState, false);
            return;
        }
        zoomFade.commit();
        ratePlot.clearPoint();
        maximumKnown = false;
        displayFrame = frame;
        channelBinning = frame.channelBin;
        fitChannels = fit;
        horizontalOffsetPx = boundViewState.horizontalOffsetPx;
        segmentsBinData = frame.segments;
        tiles.evictAll();
        raster = frame.raster != null && frame.raster.style.matches(colorLut, minValue, colorLutInvRange)
                ? frame.raster : null;
        updateViewport();
        invalidate();
    }

    boolean holdingDifference() {
        return displayFrame != null && displayFrame.projection.difference()
                && boundViewState.wantDifference && !boundViewState.projection.difference();
    }

    double colorLow() { return minValue; }
    double colorHigh() { return maxValue; }

    /** Apply a contrast or palette edit without rebuilding the source frame. */
    void refreshColors() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (boundViewState == null || holdingDifference()) return;
        scale = state.scale;
        palette = state.palette;
        spectrogramMaxCps = state.colorCeiling;
        colorBarMinFraction = state.colorBarMinFraction;
        colorBarMaxFraction = state.colorBarMaxFraction;
        updateColorBounds();
        buildColorLut();
        if (displayFrame != null && displayFrame.raster != null
                && displayFrame.raster.style.matches(colorLut, minValue, colorLutInvRange))
            raster = displayFrame.raster;
        invalidate();
    }

    double[] visibleCalibration() {
        return snapshot.calibration(visibleEndRow.segmentIndex, visibleEndRow.rowIndex);
    }

    double visibleEnergyMin() { return visibleEnergy(false); }
    double visibleEnergyMax() { return visibleEnergy(true); }

    private double visibleEnergy(boolean end) {
        if (snapshot == null || visibleEndRow == null || visibleEndChannel < 0) return Double.NaN;
        int segment = visibleEndRow.segmentIndex, row = visibleEndRow.rowIndex;
        if (!snapshot.hasCalibration(segment, row)) return Double.NaN;
        int bin = end ? visibleEndChannel : visibleStartChannel;
        bin = Math.max(0, Math.min(snapshot.channelCount()-1, bin));
        if (end) return snapshot.channelToEnergy(segment, row, bin);
        return snapshot.energy(segment, row, bin == 0 ? 0 : snapshot.originalChannel(segment, row, bin - 1) + 1);
    }

    /** Fit the requested energy interval to a supported channel group. */
    boolean setVisibleEnergyRange(double minKeV, double maxKeV) {
        if (snapshot == null || visibleEndRow == null || stateChangedListener == null
                || !Double.isFinite(minKeV) || !Double.isFinite(maxKeV) || minKeV >= maxKeV) return false;
        int segment = visibleEndRow.segmentIndex, row = visibleEndRow.rowIndex;
        int count = snapshot.channelCount();
        if (count < 2 || !snapshot.hasCalibration(segment, row)) return false;
        double low = snapshot.energy(segment, row, 0);
        double high = snapshot.channelToEnergy(segment, row, count-1);
        if (!(high > low) || maxKeV < low || minKeV > high) return false;
        int first = energyBin(segment, row, Math.max(low, minKeV), count);
        int last = energyBin(segment, row, Math.min(high, maxKeV), count);
        if (first > 0 && snapshot.energy(segment, row, snapshot.originalChannel(segment, row, first - 1) + 1)
                > minKeV) first--;
        int visible = Math.max(1, (int) plotWidth()/POINT_SIZE_PX);
        int group = 0, offset = 0;
        for (int bin : SpectrogramUIViewState.cbinValues()) {
            int columns = (count+bin-1)/bin;
            if (columns <= visible) break;
            int a = first/bin, b = last/bin;
            if (b-a+1 > visible) continue;
            group = bin;
            offset = Math.max(0, Math.min(columns-visible, (a+b+1-visible)/2));
            break;
        }
        stateChangedListener.onChannelPinch(group, offset*POINT_SIZE_PX,
                new SpectrogramUIViewState.EnergyRequest(minKeV, maxKeV, visibleCalibration()));
        return true;
    }

    private int energyBin(int segment, int row, double energy, int count) {
        int lo = 0, hi = count-1;
        while (lo < hi) {
            int mid = (lo+hi)/2;
            if (snapshot.channelToEnergy(segment, row, mid) < energy) lo = mid+1;
            else hi = mid;
        }
        return lo;
    }

    void drawProbeColumn(Canvas canvas, Paint pen, int column, float y) {
        float x = TIME_AXIS_WIDTH_PX + (column + .5f - columnOrigin()) * plotWidth()
                / (lastColumn - firstColumn + 1);
        x = Math.max(TIME_AXIS_WIDTH_PX, Math.min(TIME_AXIS_WIDTH_PX + plotWidth(), x));
        int bottom = spectrogramPlotBottomYpx(getHeight());
        pen.setStyle(Paint.Style.STROKE);
        for (int pass = 0; pass < 2; pass++) {
            pen.setColor(pass == 0 ? 0xb0000000 : 0xefffffff);
            pen.setStrokeWidth(dpToPx(pass == 0 ? 3 : 1));
            canvas.drawLine(x, PADDING_TOP_PX, x, bottom, pen);
            canvas.drawCircle(x, y, dpToPx(5), pen);
        }
        pen.setStyle(Paint.Style.FILL);
    }

    SelectionBound adjacentRow(SelectionBound row, int direction) {
        for (int i = virtualIndex(row) + direction; i >= firstLine && i <= lastLine; i += direction) {
            VirtualRowMeta meta = virtualRowsMeta[i];
            if (meta.segmentIndex >= 0) {
                int start = timeBinStart(meta);
                if (!snapshot.sameGrid(row.segmentIndex, row.rowIndex, meta.segmentIndex, start)) return null;
                return new SelectionBound(meta.segmentIndex, start);
            }
        }
        return null;
    }

    SpectrogramProbe inspectPoint(SelectionBound row, int column) {
        int s = row.segmentIndex, r = row.rowIndex;
        int group = segmentsData.get(s).timeBin(r, spectrumBinning);
        float[] values = segmentsBinData.get(s).get(group);
        return new SpectrogramProbe(getContext(), snapshot, row, column, channelBinning, spectrumBinning,
                displayFrame.projection, values[Math.min(column, values.length - 1)],
                displayFrame.traces.get(s).get(group).mean);
    }

    private boolean maximumKnown;
    private int maximumTop, maximumBottom, maximumLeft, maximumRight;
    private double cachedMaximum;

    double visibleMaximum() {
        if (!drawableWindow) return 0;
        boolean crop = boundViewState.visibleChannelsOnly;
        int left = crop ? firstColumn : 0, right = crop ? lastColumn : -1;
        if (maximumKnown && maximumTop == firstLine && maximumBottom == lastLine
                && maximumLeft == left && maximumRight == right) return cachedMaximum;
        double max = 0;
        for (int i = firstLine; i <= lastLine; i++) {
            VirtualRowMeta meta = virtualRowsMeta[i];
            if (meta.segmentIndex < 0) continue;
            float[] values = segmentsBinData.get(meta.segmentIndex).get(meta.segmentRowBinIndex);
            if (!crop || left == 0 && lastColumn + 1 == values.length) {
                max = Math.max(max, displayFrame.traces.get(meta.segmentIndex).get(meta.segmentRowBinIndex).maximum);
                continue;
            }
            max = Math.max(max, SpectrogramFrame.maximum(values, left, lastColumn + 1));
        }
        maximumTop = firstLine;
        maximumBottom = lastLine;
        maximumLeft = left;
        maximumRight = right;
        maximumKnown = true;
        cachedMaximum = max;
        return max;
    }

    void centerOn(SelectionBound anchor) {
        centerOn(anchor, 0);
    }

    int centerRemainder() {
        int half = spectrogramPlotHeightPx(getHeight()) / 2;
        return (verticalOffsetPx + half) % linePixels() - half % linePixels();
    }

    void centerOn(SelectionBound anchor, int extraPixels) {
        if (anchor == null) return;
        restoreViewportCenter(anchor);
        verticalOffsetPx += extraPixels;
        applyScrollPosition();
    }

    void alignTop(SelectionBound anchor) {
        if (anchor == null || virtualRowsMeta == null) return;
        boundViewState.pinchOffset = 0;
        verticalOffsetPx = gapRowsBefore == null ? virtualIndex(anchor) * lineHeight
                : Math.round(timeY(virtualIndex(anchor)));
        applyScrollPosition();
    }

    private void applyScrollPosition() {
        updateViewport();
        syncViewportToViewState();
        invalidate();
    }

    // Capture the original (segment, row) under the vertical center of the spectrogram plot area.
    // Gap rows are skipped by walking outward to the nearest segment row.
    SelectionBound captureViewportCenterAnchor() {
        if (this.virtualRowsMeta == null || this.virtualRowsMeta.length == 0 || lineHeight <= 0) {
            return null;
        }

        int viewHeight = getHeight();
        if (viewHeight <= 0) {
            return null;
        }

        int spgViewHeight = spectrogramPlotHeightPx(viewHeight);
        if (spgViewHeight <= 0) {
            return null;
        }

        int anchorVirtualRow = (int) timeIndex(snappedVerticalOffsetPx() + spgViewHeight / 2);
        return nearestAnchor(anchorVirtualRow);
    }

    private SelectionBound nearestAnchor(int anchorVirtualRow) {
        if (anchorVirtualRow < 0) {
            anchorVirtualRow = 0;
        }
        if (anchorVirtualRow >= this.virtualRowsMeta.length) {
            anchorVirtualRow = this.virtualRowsMeta.length - 1;
        }

        VirtualRowMeta meta = this.virtualRowsMeta[anchorVirtualRow];
        if (meta.segmentIndex < 0) {
            int forward = anchorVirtualRow + 1;
            int backward = anchorVirtualRow - 1;
            meta = null;
            while (forward < this.virtualRowsMeta.length || backward >= 0) {
                if (forward < this.virtualRowsMeta.length) {
                    VirtualRowMeta candidate = this.virtualRowsMeta[forward];
                    if (candidate.segmentIndex >= 0) {
                        meta = candidate;
                        break;
                    }
                    forward++;
                }
                if (backward >= 0) {
                    VirtualRowMeta candidate = this.virtualRowsMeta[backward];
                    if (candidate.segmentIndex >= 0) {
                        meta = candidate;
                        break;
                    }
                    backward--;
                }
            }
            if (meta == null) {
                return null;
            }
        }

        int originalRow = timeBinStart(meta);
        return new SelectionBound(meta.segmentIndex, originalRow);
    }

    // Reposition verticalOffsetPx so the given original (segment, row) sits at plot-area center.
    // Clamping is left to updateViewport.
    private void restoreViewportCenter(SelectionBound anchor) {
        if (anchor == null || this.virtualRowsMeta == null || this.virtualRowsMeta.length == 0 || lineHeight <= 0) {
            return;
        }

        int viewHeight = getHeight();
        if (viewHeight <= 0) {
            return;
        }

        int spgViewHeight = spectrogramPlotHeightPx(viewHeight);
        if (spgViewHeight <= 0) {
            return;
        }

        if (anchor.segmentIndex < 0 || anchor.segmentIndex >= segmentsData.size()) return;
        int bins = segmentsBinData.get(anchor.segmentIndex).size();
        if (bins == 0) return;
        int virtualRow = virtualIndex(anchor);
        boundViewState.pinchOffset = 0;

        int height = previewLine > 0 ? previewLine : selectionLines > 0
                ? Math.max(1, Math.min(POINT_SIZE_PX, spgViewHeight / selectionLines)) : POINT_SIZE_PX;
        int rows = intervalLines();
        if (rows > 0) {
            height = Math.max(1, spgViewHeight / rows);
            float pitch = (float) spgViewHeight / rows;
            verticalOffsetPx = gapRowsBefore == null ? (virtualRow - rows / 2) * height
                    : Math.round(timeY(virtualRow, pitch) - (rows / 2) * pitch);
        } else verticalOffsetPx = Math.round(timeY(virtualRow, height)) - (spgViewHeight / height / 2) * height;
    }

    private int gapBandHeightRows(boolean isMismatch) {
        if (this.compactGaps) {
            return 1;
        }
        int pointSizePx = Math.max(1, POINT_SIZE_PX);
        Paint paint = new Paint();
        paint.setTextSize(TEXT_FONT_SIZE_PX);
        Paint.FontMetrics fontMetrics = paint.getFontMetrics();
        float lineHeight = fontMetrics.descent - fontMetrics.ascent;
        int lineCount = isMismatch ? 2 : 1;
        float requiredHeightPx = lineCount * lineHeight + 2 * dpToPx(GAP_LABEL_VERTICAL_PADDING_DP);
        return Math.max(1, (int) Math.ceil(requiredHeightPx / pointSizePx));
    }

    // Gap mismatch check vs the previous segment:
    // 1. device info must match exactly
    // 2. calibration coefficients must match as they would in a saved spectrum file
    private SegmentMismatch classifySegmentMismatch(int previous, int current) {
        AtomSpectraSpectrogramData.SegmentData a = segmentsData.get(previous);
        AtomSpectraSpectrogramData.SegmentData b = segmentsData.get(current);
        if (a.getRowCount() == 0 || b.getRowCount() == 0 || snapshot.channelCount() == 0) {
            return SegmentMismatch.NONE;
        }
        int last = a.getRowCount() - 1;
        boolean device = !java.util.Objects.equals(a.detector, b.detector);
        boolean scale = !snapshot.sameGrid(previous, last, current, 0);
        if (device && scale) return SegmentMismatch.BOTH;
        if (device) return SegmentMismatch.DEVICE;
        return scale ? SegmentMismatch.CALIBRATION : SegmentMismatch.NONE;
    }

    // Formats a gap duration using the largest two non-zero time units (e.g. "2d 4h", "3h",
    // "12m 34s", "45s"), collapsing to a single unit when the smaller one is zero.
    String formatGapDuration(long millis) {
        long totalSeconds = millis / 1000;
        long days = totalSeconds / 86400;
        long hours = (totalSeconds % 86400) / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;

        Resources resources = getResources();
        if (days > 0) {
            return hours > 0
                    ? resources.getString(R.string.spectrogram_gap_duration_days_hours, days, hours)
                    : resources.getString(R.string.spectrogram_gap_duration_days, days);
        }
        if (hours > 0) {
            return minutes > 0
                    ? resources.getString(R.string.spectrogram_gap_duration_hours_minutes, hours, minutes)
                    : resources.getString(R.string.spectrogram_gap_duration_hours, hours);
        }
        if (minutes > 0) {
            return seconds > 0
                    ? resources.getString(R.string.spectrogram_gap_duration_minutes_seconds, minutes, seconds)
                    : resources.getString(R.string.spectrogram_gap_duration_minutes, minutes);
        }
        return resources.getString(R.string.spectrogram_gap_duration_seconds, seconds);
    }

    private void setupPxValues() {
        POINT_SIZE_PX = dpToPx(POINT_SIZE_DP);
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        switch (metrics.densityDpi) {
            case DisplayMetrics.DENSITY_LOW: // 120 dpi
                POINT_SIZE_PX = 1;
                break;
            case DisplayMetrics.DENSITY_MEDIUM: // 160 dpi
            case DisplayMetrics.DENSITY_TV: // 220 dpi??
                POINT_SIZE_PX = 2;
                break;
            case DisplayMetrics.DENSITY_HIGH: // 240 dpi
            case DisplayMetrics.DENSITY_XHIGH: // 320 dpi
                POINT_SIZE_PX = 2;
                break;
            case DisplayMetrics.DENSITY_XXHIGH: // 480 dpi
                POINT_SIZE_PX = 3;
                break;
            case DisplayMetrics.DENSITY_XXXHIGH: // 640 dpi
                POINT_SIZE_PX = 4;
                break;
        }


        lineHeight = POINT_SIZE_PX;
        TIME_AXIS_WIDTH_PX = dpToPx(TIME_AXIS_WIDTH_DP);
        TIMESTAMP_MARGIN_LEFT_PX = dpToPx(TIMESTAMP_MARGIN_LEFT_DP);
        TEXT_FONT_SIZE_PX = dpToPx(TEXT_FONT_SIZE_DP);
        TIMESTAMP_TICK_WIDTH_PX = dpToPx(TIMESTAMP_TICK_WIDTH_DP);
        ENERGY_MAJOR_TICK_HEIGHT_PX = dpToPx(ENERGY_MAJOR_TICK_HEIGHT_DP);
        ENERGY_MINOR_TICK_HEIGHT_PX = dpToPx(ENERGY_MINOR_TICK_HEIGHT_DP);
        CHANNEL_AXIS_HEIGHT_PX = dpToPx(CHANNEL_AXIS_HEIGHT_DP);
        HANDLE_SIZE_PX = dpToPx(HANDLE_SIZE_DP);
        HANDLE_TOUCH_RADIUS_PX = dpToPx(HANDLE_TOUCH_RADIUS_DP);
        PADDING_TOP_PX = dpToPx(PADDING_TOP_DP);
        PADDING_RIGHT_PX = dpToPx(PADDING_RIGHT_DP);
        axisPaint = newAxisPaint();
        pixels.setFilterBitmap(false);
    }

    // IMPORTANT: binning arithmetic works only within a single segment
    // gets the index of the first item in a bin, e.g. bin 4 with binning 8 -> 32
    private int getBinStart(int bin, int binning) {
        return bin * binning;
    }

    // gets the inclusive index of the last item in a bin, e.g. bin 4 with binning 8 -> 39
    private int getBinEnd(int bin, int binning) {
        return (bin + 1) * binning - 1;
    }

    private int getBinEnd(int bin, int binning, int maxValue) {
        return Math.min(getBinEnd(bin, binning), maxValue);
    }

    private int timeBinStart(VirtualRowMeta meta) {
        return segmentsData.get(meta.segmentIndex).binStart(meta.segmentRowBinIndex, spectrumBinning);
    }

    // for a given bound calculates appropriate row-bin and returns row index for its end
    private SelectionBound ceilBoundToRowBinEnd(SelectionBound bound) {
        AtomSpectraSpectrogramData.SegmentData segment = segmentsData.get(bound.segmentIndex);
        int bin = segment.timeBin(bound.rowIndex, spectrumBinning);
        int row = segment.binEnd(bin, spectrumBinning);

        return new SelectionBound(bound.segmentIndex, row);
    }

    // for a given bound calculates appropriate row-bin and returns row index for its start
    private SelectionBound floorBoundToRowBinStart(SelectionBound bound) {
        AtomSpectraSpectrogramData.SegmentData segment = segmentsData.get(bound.segmentIndex);
        int bin = segment.timeBin(bound.rowIndex, spectrumBinning);
        int row = segment.binStart(bin, spectrumBinning);

        return new SelectionBound(bound.segmentIndex, row);
    }

    private void measureCharts() {
        int mask = snapshot == null || boundViewState == null ? 0 : boundViewState.chartMask;
        PADDING_RIGHT_PX = getWidth() > 0 ? ratePlot.measure(mask) : 0;
        CHANNEL_AXIS_HEIGHT_PX = dpToPx(mask != 0 ? 32 : CHANNEL_AXIS_HEIGHT_DP);
    }

    private void updateViewport() {
        updateViewport(null);
    }

    private void updateViewport(TimeAnchor point) {
        fixedRates = null;
        drawableWindow = false;
        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }

        measureCharts();
        List<float[]> firstNonEmptyBinData = null;
        if (this.segmentsBinData != null) {
            for (List<float[]> segmentBinData : this.segmentsBinData) {
                if (!segmentBinData.isEmpty()) {
                    firstNonEmptyBinData = segmentBinData;
                }
            }
        }
        if (firstNonEmptyBinData == null) {
            return;
        }

        int spgViewWidth = viewWidth - TIME_AXIS_WIDTH_PX - PADDING_RIGHT_PX;
        int spgViewHeight = spectrogramPlotHeightPx(viewHeight);

        if (spgViewWidth < POINT_SIZE_PX || spgViewHeight < POINT_SIZE_PX) {
            // view smaller than its axis/color-bar chrome (e.g. narrow split-window slot):
            // the plot area would be negative and produce degenerate array/setPixels sizes
            return;
        }

        int virtualRowsCount = this.virtualRowsMeta.length;
        int colBinsCount = firstNonEmptyBinData.get(0).length; // first row of first segment

        // Grouping changes the data in a line, not its height. Only a complete
        // overview fills the plot automatically, including fractional pixels.
        // A growing live overview resumes scrolling when it reaches native pitch.
        boolean fit = boundViewState.fitTime && snapshot.source != null
                && snapshot.totalRows() == snapshot.rowCount() && virtualRowsCount > 0
                && (!snapshot.source.live || virtualRowsCount <= linesPerScreen());
        lineHeight = fit ? Math.max(1, spgViewHeight / virtualRowsCount) : POINT_SIZE_PX;
        if (selectionLines > 0) lineHeight = Math.max(1, Math.min(lineHeight, spgViewHeight / selectionLines));
        if (previewLine > 0) lineHeight = previewLine;
        displayLineHeight = fit && virtualRowsCount <= spgViewHeight / lineHeight
                ? (float) spgViewHeight / virtualRowsCount : lineHeight;
        int gaps = gapRowsBefore == null ? 0 : gapRowsBefore[virtualRowsCount];
        if (fit && gaps > 0 && virtualRowsCount > gaps) {
            displayLineHeight = Math.max(1, (spgViewHeight - gaps * POINT_SIZE_PX) / (float) (virtualRowsCount - gaps));
            lineHeight = (int) displayLineHeight;
        }
        int interval = intervalLines();
        if (interval > 0) {
            // Keep integer scroll coordinates for paging, and spread fractional pixels over all rows.
            lineHeight = Math.max(1, spgViewHeight / interval);
            displayLineHeight = (float) spgViewHeight / interval;
        }
        // A pinch that reaches the overview still has a pivot. Fit both
        // sides around it. The explicit "Show full recording" has no pivot.
        TimeAnchor overview = fit && previewLine == 0 ? boundViewState.fitPoint : null;
        if (overview != null) {
            SelectionBound row = snapshot.atRow(overview.row);
            if (row != null) {
                float index = indexOfPoint(row, overview);
                float y = overview.focus * spgViewHeight;
                float before = gaps == 0 ? 0 : gapRows(index);
                float after = gaps - before;
                if (index > before)
                    displayLineHeight = Math.min(displayLineHeight, (y - before * POINT_SIZE_PX) / (index - before));
                if (virtualRowsCount - index > after)
                    displayLineHeight = Math.min(displayLineHeight,
                            (spgViewHeight - y - after * POINT_SIZE_PX) / (virtualRowsCount - index - after));
                if (displayLineHeight < 1) {
                    // Keeping the pivot and showing everything would collapse
                    // several groups into one pixel. Keep the viewport pannable.
                    point = overview;
                    overview = boundViewState.fitPoint = null;
                    boundViewState.fitTime = false;
                    displayLineHeight = lineHeight = POINT_SIZE_PX;
                } else {
                    lineHeight = (int) displayLineHeight;
                    verticalOffsetPx = Math.round(timeY(index) - y);
                    boundViewState.pinchOffset = verticalOffsetPx;
                    point = null;
                }
            }
        }
        int virtualRowHeightPx = lineHeight;
        int colBinWidthPx = POINT_SIZE_PX;
        int maxVirtualRowsInView = interval > 0 ? interval : spgViewHeight / virtualRowHeightPx;
        int maxColBinsInView = fitChannels ? colBinsCount : Math.max(1, spgViewWidth / colBinWidthPx);

        // validate offset values
        int totalBinnedSpgHeight = virtualRowsCount * virtualRowHeightPx;
        int logicalHeight = interval > 0 ? interval * lineHeight : spgViewHeight;
        int maxVerticalOffset = Math.max(0, totalBinnedSpgHeight - maxVirtualRowsInView * virtualRowHeightPx);
        // A mixed grid scrolls in pixels because gaps and data have different pitches.
        if (gaps > 0) {
            totalBinnedSpgHeight = Math.round(timeY(virtualRowsCount));
            logicalHeight = spgViewHeight;
            maxVerticalOffset = Math.max(0, totalBinnedSpgHeight - logicalHeight);
        }
        SelectionBound pivot = point == null ? null : snapshot.atRow(point.row);
        if (pivot != null) {
            // Use the final grid (including a reused cache level), not the
            // estimated page center used to schedule the read.
            float index = indexOfPoint(pivot, point);
            float y = point.focus * spgViewHeight;
            verticalOffsetPx = gaps > 0 ? Math.round(timeY(index) - y)
                    : Math.round((index - y / displayLineHeight) * lineHeight);
            // Integer scrolling and fractional pitches can put a tap just
            // across a group boundary after rounding the raster offset.
            int hit = (int) Math.floor(timeIndex(y + Math.round(displayOffset())));
            verticalOffsetPx += (int) index - hit;
            boundViewState.pinchOffset = verticalOffsetPx;
        }
        int limit = boundViewState.pinchOffset;
        int min = Math.max(1 - logicalHeight, Math.min(0, limit));
        int max = Math.min(totalBinnedSpgHeight - 1, Math.max(maxVerticalOffset, limit));
        verticalOffsetPx = Math.max(min, Math.min(verticalOffsetPx, max));
        boundViewState.pinchOffset = verticalOffsetPx < 0 || verticalOffsetPx > maxVerticalOffset
                ? verticalOffsetPx : 0;

        int totalBinnedSpgWidth = colBinsCount * colBinWidthPx;
        if (colBinsCount <= maxColBinsInView) {
            horizontalOffsetPx = 0;
        } else {
            if (horizontalOffsetPx < 0) {
                horizontalOffsetPx = 0;
            }

            int maxOffset = totalBinnedSpgWidth - maxColBinsInView * colBinWidthPx;
            if (horizontalOffsetPx >= maxOffset) {
                horizontalOffsetPx = maxOffset;
            }
        }

        // render visible area
        int virtualRowStart = Math.max(0, verticalOffsetPx / virtualRowHeightPx);
        int virtualRowEnd = Math.min(virtualRowsCount - 1,
                (verticalOffsetPx + logicalHeight - 1) / virtualRowHeightPx);
        if (overview != null || gaps > 0) {
            virtualRowStart = Math.max(0, (int) timeIndex(verticalOffsetPx));
            virtualRowEnd = Math.min(virtualRowsCount - 1,
                    (int) Math.ceil(timeIndex(verticalOffsetPx + spgViewHeight)) - 1);
        }

        int colBinStart = Math.max(0, horizontalOffsetPx / colBinWidthPx);
        int colBinEnd = Math.min(colBinsCount - 1, colBinStart + maxColBinsInView - 1);

        drawableWindow = true;
        boolean rowsChanged = firstLine != virtualRowStart || lastLine != virtualRowEnd;
        firstLine = virtualRowStart;
        lastLine = virtualRowEnd;
        firstColumn = colBinStart;
        lastColumn = colBinEnd;
        setVisibleRangeSnapshot(firstLine, lastLine, firstColumn, lastColumn);
        ratePlot.checkPoint();
        // Include short recordings and partially visible groups. The archive itself
        // may already have grown since this frame was published.
        if (snapshot.source != null && snapshot.source.live) {
            autoScroll = snapshot.globalRow(visibleEndRow) == snapshot.totalRows() - 1;
        } else if (totalBinnedSpgHeight >= logicalHeight) {
            autoScroll = verticalOffsetPx == maxVerticalOffset
                    && snapshot.firstRow() + snapshot.rowCount() == snapshot.totalRows();
        }
        if (stateChangedListener != null && (rowsChanged || reportedPage != snapshot)) {
            reportedPage = snapshot;
            stateChangedListener.onViewportChanged();
        }

        // notify listener about visible channel range changes
        // TODO: looks like not optimal place to do notification
        if (visibleStartChannel != reportedVisibleStartChannel || visibleEndChannel != reportedVisibleEndChannel) {
            reportedVisibleStartChannel = visibleStartChannel;
            reportedVisibleEndChannel = visibleEndChannel;
            if (stateChangedListener != null) {
                stateChangedListener.onVisibleChannelsChanged(visibleStartChannel, visibleEndChannel);
            }
        }

        syncViewportToViewState();
    }

    private AtomSpectraSpectrogramData.Snapshot reportedPage;

    // Tiles contain one texel per data cell. Reuse them while panning on the same
    // frame. buildColorLut invalidates the cache for a new frame, palette or contrast.
    private int rasterColumns;
    private SpectrogramRaster raster;

    SpectrogramRaster.Style rasterStyle(boolean fit) {
        return new SpectrogramRaster.Style(colorLut, minValue, colorLutInvRange,
                fit ? getWidth() - TIME_AXIS_WIDTH_PX - PADDING_RIGHT_PX : 0);
    }

    int firstDisplayLine() { return firstLine; }
    int endDisplayLine() { return lastLine + 1; }
    int channelOffsetBins(int offsetPx) { return Math.max(0, offsetPx / POINT_SIZE_PX); }
    int channelBinsOnScreen() { return Math.max(1, (int) plotWidth() / POINT_SIZE_PX); }

    // When several channels project to one pixel, retain even a one-channel peak.
    static float pixelPeak(float[] row, int pixel, int columns) {
        return pixelPeak(row, pixel, columns, false);
    }

    static float pixelPeak(float[] row, int pixel, int columns, boolean signed) {
        return row[peakColumn(row, pixel, columns, signed)];
    }

    // Match the exact group that supplied a compressed pixel, including negative differences.
    static int peakColumn(float[] row, int pixel, int columns, boolean signed) {
        int begin = pixel * row.length / columns;
        int end = (pixel + 1) * row.length / columns;
        int best = begin;
        for (int i = begin + 1; i < end; i++) {
            if (!Float.isNaN(row[i]) && (Float.isNaN(row[best]) ||
                    (signed ? Math.abs(row[i]) > Math.abs(row[best]) : row[i] > row[best]))) best = i;
        }
        return best;
    }

    private Bitmap tile(int x, int y) {
        int key = y * (AtomSpectraSpectrogramData.CHANNEL_COUNT / TILE) + x / TILE;
        Bitmap image = tiles.get(key);
        if (image != null) return image;
        for (int i = y, pos = 0; i < Math.min(y + TILE, virtualRowsMeta.length); i++, pos += TILE) {
            VirtualRowMeta meta = virtualRowsMeta[i];
            if (meta.segmentIndex < 0) {
                java.util.Arrays.fill(tilePixels, pos, pos + TILE, GAP_BAND_COLOR);
            } else {
                float[] row = segmentsBinData.get(meta.segmentIndex).get(meta.segmentRowBinIndex);
                int end = Math.min(rasterColumns, x + TILE);
                for (int col = x; col < end; col++) {
                    float v = rasterColumns == row.length ? row[col] : pixelPeak(row, col, rasterColumns, signed);
                    tilePixels[pos + col - x] = Float.isNaN(v) || Float.isInfinite(v)
                            ? (signed ? 0xff404040 : Color.BLACK) : mapValueToColor(v);
                }
            }
        }
        image = Bitmap.createBitmap(tilePixels, TILE, TILE, Bitmap.Config.ARGB_8888);
        tiles.put(key, image);
        return image;
    }

    SpectrogramRatePlot rates() { return ratePlot; }
    void chartsChanged() {
        ratePlot.clearPoint();
        if (snapshot != null && boundViewState != null) updateViewport();
        invalidate();
    }
    void editRateAxis(boolean peak) { stateChangedListener.onRateAxis(peak); }

    void rateTap(float y, boolean peak, double low, double high) {
        if (!drawableWindow) return;
        SelectionBound row = rowAt(y);
        if (row == null) return;
        if (peak) {
            int target = virtualIndex(row);
            int radius = Math.max(1, (int)Math.ceil(dpToPx(10) / displayLineHeight));
            int hit = -1;
            for (int i = Math.max(firstLine, target-radius); i <= Math.min(lastLine, target+radius); i++) {
                SpectrogramFrame.Rate sample = SpectrogramRatePlot.at(displayFrame, virtualRowsMeta[i]);
                if (sample == null || sample.peak < low || sample.mean > high) continue;
                if (hit < 0 || Math.abs(i-target) < Math.abs(hit-target)) hit = i;
            }
            if (hit < 0) return;
            VirtualRowMeta meta = virtualRowsMeta[hit];
            SpectrogramFrame.Rate r = SpectrogramRatePlot.at(displayFrame, meta);
            if (r == null || r.peak < 0) return;
            long exact = snapshot.globalRow(new SelectionBound(meta.segmentIndex, r.peakRow));
            stateChangedListener.onRateSelection(exact, exact);
        } else stateChangedListener.onRateSelection(snapshot.globalRow(row),
                snapshot.globalRow(ceilBoundToRowBinEnd(row)));
    }

    private int peakIndex() {
        if (!drawableWindow) return -1;
        double maximum = -1;
        int best = -1;
        for (int i = firstLine; i <= lastLine; i++) {
            VirtualRowMeta meta = virtualRowsMeta[i];
            SpectrogramFrame.Rate rate = SpectrogramRatePlot.at(displayFrame, meta);
            if (rate != null && rate.peak > maximum) {
                maximum = rate.peak;
                best = i;
            }
        }
        return best;
    }

    double visiblePeakRate() {
        int best = peakIndex();
        return best < 0 ? -1 : SpectrogramRatePlot.at(displayFrame, virtualRowsMeta[best]).peak;
    }

    long visiblePeak() {
        int best = peakIndex();
        if (best < 0) return -1;
        VirtualRowMeta meta = virtualRowsMeta[best];
        int local = SpectrogramRatePlot.at(displayFrame, meta).peakRow;
        return snapshot.globalRow(new SelectionBound(meta.segmentIndex, local));
    }

    private final Paint pausePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // The last 10 dp of the axis belong to pause marks and ticks, never to text.
    private float pauseLeft() { return TIME_AXIS_WIDTH_PX - dpToPx(10); }

    private void drawPauses(Canvas c, int from, int to) {
        if (snapshot.source == null) return;
        pausePaint.setColor(0xffc7d7dc);
        pausePaint.setStrokeWidth(Math.max(1, dpToPx(1)));
        float left = pauseLeft(), unit = (TIME_AXIS_WIDTH_PX - left) / 10f;
        float previous = Float.NEGATIVE_INFINITY;
        int save = c.save();
        c.clipRect(left, PADDING_TOP_PX, TIME_AXIS_WIDTH_PX, spectrogramPlotBottomYpx(getHeight()));
        for (int i = from; i < to; i++) {
            SpectrogramFrame.Rate line = SpectrogramRatePlot.at(displayFrame, virtualRowsMeta[i]);
            if (line == null || !line.gap) continue;
            float y = PADDING_TOP_PX + timeY(i + .5f) - projectedOffset;
            if (y - previous < 11 * unit) continue;
            c.drawLine(left + unit, y + 4*unit, left + 4*unit, y - 4*unit, pausePaint);
            c.drawLine(left + 4*unit, y + 4*unit, left + 7*unit, y - 4*unit, pausePaint);
            previous = y;
        }
        c.restoreToCount(save);
    }

    boolean inspectPause(float x, float y, SpectrogramDisplay display) {
        if (!drawableWindow || snapshot.source == null || x < pauseLeft() - dpToPx(3)
                || x > TIME_AXIS_WIDTH_PX || !inPlot(y)) return false;
        int index = (int) timeIndex(y - PADDING_TOP_PX + snappedVerticalOffsetPx());
        int radius = Math.max(1, (int)Math.ceil(dpToPx(11)/displayLineHeight));
        for (int k = 0; k <= 2*radius; k++) {
            int i = index + (k%2 == 0 ? k/2 : -1-k/2);
            if (i < firstLine || i > lastLine) continue;
            VirtualRowMeta meta = virtualRowsMeta[i];
            if (meta.gapIndex >= 0) {
                ToastHelper.showToastOnly(getContext(), gapsMeta.get(meta.gapIndex).durationLabel);
                return true;
            }
            if (!SpectrogramRatePlot.at(displayFrame, meta).gap) continue;
            SelectionBound first = new SelectionBound(meta.segmentIndex, timeBinStart(meta));
            display.gap(snapshot.globalRow(first), snapshot.globalRow(ceilBoundToRowBinEnd(first)));
            return true;
        }
        return false;
    }

    // Keep only the drawing commands for the duration of a drag. Scrolling,
    // chart updates and page changes invalidate the backdrop as usual.
    private SliceBackdrop sliceBackdrop;

    @Override public void invalidate() {
        sliceBackdrop = null;
        super.invalidate();
    }

    @androidx.annotation.RequiresApi(29)
    private final class SliceBackdrop {
        private final android.graphics.RenderNode node = new android.graphics.RenderNode("Spectrogram behind selection");

        void draw(Canvas canvas) {
            if (!node.hasDisplayList() || node.getWidth() != getWidth() || node.getHeight() != getHeight()) {
                node.setPosition(0, 0, getWidth(), getHeight());
                Canvas recording = node.beginRecording();
                try {
                    drawWindow(recording, false);
                } finally {
                    node.endRecording();
                }
            }
            canvas.drawRenderNode(node);
        }
    }

    // During a horizontal pinch the time axis and the rate curves do not move.
    // Leave the asynchronous energy band uncached while its values can change.
    private FixedRates fixedRates;

    @androidx.annotation.RequiresApi(29)
    private final class FixedRates {
        final android.graphics.RenderNode node = new android.graphics.RenderNode("Spectrogram rates");

        void draw(Canvas canvas, int from, int to, int height) {
            if (!node.hasDisplayList()) {
                int left = getWidth() - ratePlot.width;
                node.setPosition(left, 0, getWidth(), getHeight());
                node.setUseCompositingLayer(SpectrogramMemory.profile() == 0
                        && (long) ratePlot.width * getHeight() <= 1024 * 1024, null);
                Canvas recording = node.beginRecording();
                try {
                    recording.translate(-left, 0);
                    drawRates(recording, from, to, height);
                } finally {
                    node.endRecording();
                }
            }
            canvas.drawRenderNode(node);
        }
    }

    private void drawRates(Canvas canvas, int from, int to, int height) {
        ratePlot.draw(canvas, displayFrame, virtualRowsMeta, from, to,
                PADDING_TOP_PX, height, projectedOffset, displayLineHeight, CHANNEL_AXIS_HEIGHT_PX);
    }

    private int displayColumns(int width) {
        // Stretch the existing raster while the grip moves. Re-bin once on release.
        if (fitChannels && ratePlot.resizing() && rasterColumns > 0) return rasterColumns;
        return fitChannels ? Math.min(width, (int)plotWidth())
                : (snapshot.channelCount() + channelBinning - 1) / channelBinning;
    }

    private void drawWindow(Canvas canvas, boolean overlays) {
        int viewWidth = getWidth(), viewHeight = getHeight();
        int plotHeight = spectrogramPlotHeightPx(viewHeight);
        int width = lastColumn - firstColumn + 1;
        if (width <= 0 || lastLine < firstLine) {
            canvas.drawColor(Color.BLACK);
            return;
        }
        int columns = displayColumns(width);
        if (columns != rasterColumns) {
            tiles.evictAll();
            rasterColumns = columns;
        }

        // Projection is local to drawing. The current snapshot is still the source
        // of truth for taps, selections and exports until the next page is ready.
        boolean scaleX = pinchX && pinchFactor != 1;
        float oldHeight = displayLineHeight;
        projectedOffset = displayOffset();
        if (!pinchX && (pinchFactor != 1 || projectedCenter >= 0 || pinching && pinchAxisLocked)) {
            float h = projectedCenter < 0 && resizingRows() ? rowPitch()
                    : oldHeight*pinchFactor;
            // Returning to the original pitch and position must preserve a fractional
            // interval offset. A pan or a newly appended row can still move the anchor.
            int offset = Math.round(timeOffset(h));
            if (offset != Math.round(projectedOffset) || h != oldHeight) projectedOffset = offset;
            displayLineHeight = h;
        }
        int from = Math.max(0, (int) timeIndex(projectedOffset));
        int to = Math.min(virtualRowsMeta.length, (int) Math.ceil(timeIndex(projectedOffset + plotHeight)));
        float visible = scaleX ? Math.min((float)Math.ceil((double)snapshot.channelCount()/channelBinning),
                width/pinchFactor) : width;
        float start = scaleX ? pinchColumnStart(visible) : firstColumn;
        float stride = (float)columns / (float)Math.ceil((double)snapshot.channelCount()/channelBinning);
        // Binning determines the data resolution, never the width of the plot.
        float rendered = plotWidth();
        float columnWidth = rendered / (visible * stride);
        float left = (scaleX ? start : columnOrigin()) * stride;
        int x0 = Math.max(0, (int)left);
        int x1 = Math.min(columns, (int)Math.ceil(left+rendered/columnWidth));
        boolean useRaster = raster != null && raster.image.getWidth() == columns;
        boolean projecting = pinchFactor != 1 || projectedCenter >= 0;
        // On a covered, gap-free viewport the texture replaces every plot pixel.
        // Clear only the margins. Partial pages, tiles and gaps need a full backing.
        if (useRaster && !raster.image.hasAlpha() && fitChannels && !scaleX && left == 0
                && x0 == 0 && x1 == columns && from < to
                && virtualRowsMeta[from].segmentIndex >= 0 && remainingBins(virtualRowsMeta[from]) >= to - from
                && Math.round(timeY(from) - projectedOffset) <= 0
                && Math.round(timeY(to) - projectedOffset) >= plotHeight) {
            int bottom = PADDING_TOP_PX + plotHeight;
            canvas.drawRect(0, 0, viewWidth, PADDING_TOP_PX, erasePaint);
            canvas.drawRect(0, PADDING_TOP_PX, TIME_AXIS_WIDTH_PX, bottom, erasePaint);
            canvas.drawRect(TIME_AXIS_WIDTH_PX + rendered, PADDING_TOP_PX, viewWidth, bottom, erasePaint);
            canvas.drawRect(0, bottom, viewWidth, viewHeight, erasePaint);
        } else {
            canvas.drawColor(Color.BLACK);
        }
        canvas.save();
        canvas.clipRect(TIME_AXIS_WIDTH_PX, PADDING_TOP_PX, TIME_AXIS_WIDTH_PX+rendered, PADDING_TOP_PX+plotHeight);
        if (useRaster) {
            if (projecting) zoomFade.capture(512, TIME_AXIS_WIDTH_PX, PADDING_TOP_PX, (int) rendered, plotHeight);
            int row = from;
            while (row < to) {
                VirtualRowMeta meta = virtualRowsMeta[row];
                if (meta.segmentIndex < 0) { row++; continue; }
                int stop = stripEnd(row, to);
                int y = raster.starts[meta.segmentIndex] + meta.segmentRowBinIndex;
                sourceRect.set(x0, y, x1, y+stop-row);
                drawCells(canvas, raster.image, x0, x1, row, stop, left, columnWidth);
                row = stop;
            }
        } else {
            int profile = SpectrogramMemory.profile();
            // While zooming out, retain the newly exposed tiles up to the same
            // budget as a prepared raster. Otherwise each frame evicts its start.
            int kib = profile == 2 ? 512 : profile == 1 ? 1024
                    : !pinchX && pinchFactor < 1 && raster == null ? 8192 : 2048;
            int limit = kib * 1024 / TILE_BYTES;
            if (tiles.maxSize() != limit) tiles.resize(limit);
            if (projecting) zoomFade.capture(limit, TIME_AXIS_WIDTH_PX, PADDING_TOP_PX, (int) rendered, plotHeight);
            for (int top = from; top < to; ) {
                int y = top / TILE * TILE;
                int bottom = Math.min(to, y + TILE);
                if (!gapsMeta.isEmpty() && displayLineHeight != POINT_SIZE_PX)
                    bottom = stripEnd(top, bottom);
                for (int x = x0 / TILE * TILE; x < x1; x += TILE) {
                    int l = Math.max(x0, x), r = Math.min(x1, x + TILE);
                    sourceRect.set(l - x, top - y, r - x, bottom - y);
                    drawCells(canvas, tile(x, y), l, r, top, bottom, left, columnWidth);
                }
                top = bottom;
            }
        }
        boolean fading = !projecting && zoomFade.draw(canvas, android.os.SystemClock.uptimeMillis());
        if (fading) postInvalidateOnAnimation();
        canvas.restore();
        if (!compactGaps && !gapsMeta.isEmpty()) {
            visibleGaps.clear();
            for (int i = from; i < to; ) {
                VirtualRowMeta meta = virtualRowsMeta[i];
                if (meta.gapIndex >= 0) {
                    visibleGaps.add(meta.gapIndex);
                    i++;
                } else {
                    i += remainingBins(meta);
                }
            }
            renderGapLabels(canvas, visibleGaps, viewWidth, plotHeight);
        }
        if (ratePlot.width > 0 && (scaleX || fading) && android.os.Build.VERSION.SDK_INT >= 29
                && canvas.isHardwareAccelerated() && (boundViewState.chartMask & (1 << SpectrogramChartsView.BAND)) == 0) {
            if (fixedRates == null) fixedRates = new FixedRates();
            fixedRates.draw(canvas, from, to, plotHeight);
        } else {
            fixedRates = null;
            if (ratePlot.width > 0) drawRates(canvas, from, to, plotHeight);
        }
        placeSliceLabels();
        drawTimeAxis(canvas, from, to-1, plotHeight);
        drawPauses(canvas, from, to);
        // At the right edge a fraction of the last group can round past the spectrum.
        int axisStart = Math.min(Math.round(start), (snapshot.channelCount() - 1) / channelBinning);
        drawFooter(canvas, axisStart, Math.max(1, Math.round(visible)), Math.round(rendered));
        if (overlays) {
            drawRegionHandles(canvas);
            ratePlot.drawProbe(canvas);
        }
        displayLineHeight = oldHeight;
        projectedOffset = Float.NaN;
    }

    private final HashSet<Integer> visibleGaps = new HashSet<>();

    // Round at the same boundaries in both renderers, including the first
    // partial tile after a gap. Gap and data strips can have different pitches.
    private int stripEnd(int row, int end) {
        if (displayLineHeight != (int) displayLineHeight)
            end = Math.min(end, row + TILE - row % TILE);
        VirtualRowMeta meta = virtualRowsMeta[row];
        if (meta.segmentIndex >= 0) return Math.min(end, row + remainingBins(meta));
        int next = row + 1;
        while (next < end && virtualRowsMeta[next].segmentIndex < 0) next++;
        return next;
    }

    private int remainingBins(VirtualRowMeta row) {
        return segmentsBinData.get(row.segmentIndex).size() - row.segmentRowBinIndex;
    }

    private void drawCells(Canvas canvas, Bitmap bitmap, int left, int right, int top, int bottom,
                           float first, float step) {
        target.set(TIME_AXIS_WIDTH_PX + Math.round((left-first)*step),
                PADDING_TOP_PX + Math.round(timeY(top) - projectedOffset),
                TIME_AXIS_WIDTH_PX + Math.round((right-first)*step),
                PADDING_TOP_PX + Math.round(timeY(bottom) - projectedOffset));
        canvas.drawBitmap(bitmap, sourceRect, target, pixels);
        if (pinchFactor != 1 || projectedCenter >= 0) zoomFade.remember(bitmap, sourceRect, target);
    }

    private static final class TimeLabel {
        final String day, date, minutes, seconds;

        TimeLabel(String stamp) {
            int space = stamp.indexOf(' ');
            day = stamp.substring(0, space);
            date = day.substring(0, 5);
            seconds = stamp.substring(space + 1);
            minutes = seconds.substring(0, 5);
        }
    }

    private final android.util.LruCache<Long, TimeLabel> timeLabels = new android.util.LruCache<>(512);

    private TimeLabel timeLabel(long timestamp) {
        TimeLabel label = timeLabels.get(timestamp);
        if (label == null) {
            label = new TimeLabel(dateFormat.format(new Date(timestamp)));
            timeLabels.put(timestamp, label);
        }
        return label;
    }

    private void drawTimeAxis(Canvas canvas, int virtualRowStart, int virtualRowEnd, int spgViewHeight) {
        Paint paint = axisPaint;
        paint.setTextAlign(Paint.Align.RIGHT);
        float right = pauseLeft() - dpToPx(1);
        int stride = Math.max(1, (int) Math.ceil(dpToPx(29) / Math.max(1f, displayLineHeight)));
        int first = Math.max(0, virtualRowStart);
        int end = Math.min(virtualRowsMeta.length-1, virtualRowEnd);
        String previousDate = "";
        float lastY = -dpToPx(35);
        long lastTime = 0;
        for (int i = first; i <= end; i = i == end ? end + 1 : Math.min(i + stride, end)) {
            VirtualRowMeta meta = virtualRowsMeta[i];
            if (meta.segmentIndex < 0) continue;
            AtomSpectraSpectrogramData.SegmentData segment = segmentsData.get(meta.segmentIndex);
            int row = segment.stored(segment.binEnd(meta.segmentRowBinIndex, spectrumBinning));
            List<Long> timestamps = segment.getTimestamps();
            if (row < 0 || row >= timestamps.size() || timestamps.get(row) == 0) continue;
            float y = PADDING_TOP_PX + timeY(i + .5f) - projectedOffset;
            float padding = TEXT_FONT_SIZE_PX / 2f;
            y = Math.max(padding, Math.min(spgViewHeight - padding, y));
            if (y - lastY < TEXT_FONT_SIZE_PX * 1.15f
                    || (i != end && y > spgViewHeight - padding - TEXT_FONT_SIZE_PX * 1.15f)) continue;
            long stamp = timestamps.get(row);
            TimeLabel label = timeLabel(stamp);
            boolean seconds = lastTime != 0 && Math.abs(stamp - lastTime) < 60000;
            String time = seconds ? label.seconds : label.minutes;
            // Keep each clock aligned with its tick. At the top edge (or after
            // another close date) put the day underneath instead of clipping it.
            float labelBottom = y;
            if (!label.day.equals(previousDate)) {
                boolean above = y >= padding + TEXT_FONT_SIZE_PX && y - lastY >= 2.15f * TEXT_FONT_SIZE_PX;
                float dateY = above ? y - TEXT_FONT_SIZE_PX : y + TEXT_FONT_SIZE_PX;
                if (dateY > spgViewHeight - padding) {
                    if (i != end) continue;
                    // At midnight the final tick may have room for only the new date.
                    dateY = y;
                }
                int timeColor = paint.getColor();
                paint.setColor(0xff70deec);
                canvas.drawText(label.date, right, dateY + TEXT_FONT_SIZE_PX * .35f, paint);
                paint.setColor(timeColor);
                if (dateY == y) break;
                labelBottom = Math.max(y, dateY);
            }
            lastTime = stamp;
            // Hinted glyphs can round up independently after resizing.
            if (seconds) {
                for (int attempt = 0; attempt < 3; attempt++) {
                    float width = paint.measureText(time);
                    if (width <= right) break;
                    paint.setTextSize(paint.getTextSize() * (right - 1) / width);
                }
            }
            canvas.drawText(time, right, y + paint.getTextSize()*.35f, paint);
            if (seconds) paint.setTextSize(TEXT_FONT_SIZE_PX);
            canvas.drawLine(TIME_AXIS_WIDTH_PX-dpToPx(2), y, TIME_AXIS_WIDTH_PX, y, paint);
            ratePlot.guide(canvas, y, 0);
            previousDate = label.day;
            lastY = labelBottom;
        }
        paint.setTextAlign(Paint.Align.LEFT);
        drawTimeAxisLine(canvas, paint, spgViewHeight);
    }

    // only the time axis line, energy axis line and color bar are shown until the first spectrogram row arrives
    private void renderEmptyView(Canvas canvas, int viewWidth, int viewHeight) {
        int spgViewWidth = viewWidth - TIME_AXIS_WIDTH_PX - PADDING_RIGHT_PX;
        int spgViewHeight = spectrogramPlotHeightPx(viewHeight);
        if (spgViewWidth < POINT_SIZE_PX || spgViewHeight < POINT_SIZE_PX) {
            return;
        }

        Paint paint = newAxisPaint();
        drawTimeAxisLine(canvas, paint, spgViewHeight);

        float baselineY = energyAxisBaselineYpx(viewHeight) - 0.5f;
        canvas.drawLine(TIME_AXIS_WIDTH_PX, baselineY, TIME_AXIS_WIDTH_PX + spgViewWidth, baselineY, paint);


    }

    private Paint newAxisPaint() {
        Paint paint = new Paint();
        paint.setAntiAlias(true);
        paint.setColor(Color.WHITE);
        paint.setTextSize(TEXT_FONT_SIZE_PX);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeWidth(dpToPx(STROKE_WIDTH_DP));
        return paint;
    }

    private void drawTimeAxisLine(Canvas canvas, Paint paint, int spgViewHeight) {
        canvas.drawLine(TIME_AXIS_WIDTH_PX - 0.5f, PADDING_TOP_PX,
                TIME_AXIS_WIDTH_PX - 0.5f, spgViewHeight + PADDING_TOP_PX, paint);
    }

    // Keep the drawing commands, not a second screen-sized bitmap. Page and palette
    // changes invalidate the recording. The last visible row can change calibration
    // within a page, so check the actual grid even during a vertical fling.
    private boolean footerDirty = true;
    private Footer footer;

    private void drawFooter(Canvas canvas, int start, int count, int width) {
        if (android.os.Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated()
                && !(pinchX && pinchFactor != 1)
                && visibleEndRow != null && snapshot.source != null && !snapshot.source.live) {
            if (footer == null) footer = new Footer();
            footer.draw(canvas, start, count, width);
        } else {
            renderFooter(canvas, start, count, width);
        }
    }

    private void renderFooter(Canvas canvas, int start, int count, int width) {
        renderEnergyAndChannelAxes(canvas, axisPaint, getHeight(), start, count, width);
    }

    @androidx.annotation.RequiresApi(29)
    private final class Footer {
        private final android.graphics.RenderNode node = new android.graphics.RenderNode("Spectrogram axes");
        private SelectionBound row;
        private int first, bins, pixelsWide, binSize, rowWidth;

        void draw(Canvas canvas, int start, int count, int width) {
            SelectionBound end = visibleEndRow;
            AtomSpectraSpectrogramData.SegmentData data = segmentsData.get(end.segmentIndex);
            int columns = data.getSpectrogram().get(data.stored(end.rowIndex)).length;
            // Cache only the static footer in the compositor. Leave the scrolling
            // texture and dynamic overlays outside the layer.
            int top = Math.max(0, energyAxisBaselineYpx(getHeight()) - dpToPx(STROKE_WIDTH_DP) - 1);
            if (footerDirty || !node.hasDisplayList() || node.getWidth() != getWidth()
                    || node.getTop() != top || node.getBottom() != getHeight() || first != start || bins != count
                    || pixelsWide != width || binSize != channelBinning || rowWidth != columns
                    || !snapshot.sameGrid(row.segmentIndex, row.rowIndex, end.segmentIndex, end.rowIndex)) {
                node.setPosition(0, top, getWidth(), getHeight());
                node.setUseCompositingLayer(SpectrogramMemory.profile() == 0
                        && (long) getWidth() * (getHeight() - top) <= 256 * 1024, null);
                Canvas recording = node.beginRecording();
                try {
                    recording.translate(0, -top);
                    renderFooter(recording, start, count, width);
                } finally {
                    node.endRecording();
                }
                first = start;
                bins = count;
                pixelsWide = width;
                binSize = channelBinning;
                rowWidth = columns;
                row = end;
                footerDirty = false;
            }
            canvas.drawRenderNode(node);
        }
    }

    private void renderEnergyAndChannelAxes(Canvas canvas, Paint paint, int viewHeight, int colBinStart,
                                            int width, int renderedWidthPx) {
        if (snapshot == null || visibleEndRow == null || renderedWidthPx <= 0) return;
        int segment = visibleEndRow.segmentIndex, row = visibleEndRow.rowIndex;
        int y = energyAxisBaselineYpx(viewHeight);
        boolean calibrated = snapshot.hasCalibration(segment, row);
        int first = Math.max(0, colBinStart * channelBinning);
        int last = Math.min(snapshot.channelCount()-1, (colBinStart + width) * channelBinning - 1);
        if (last < first) return;
        double low = calibrated ? snapshot.channelToEnergy(segment, row, first)
                : snapshot.originalChannel(segment, row, first);
        double high = calibrated ? snapshot.channelToEnergy(segment, row, last)
                : snapshot.originalChannel(segment, row, last);
        if (!(high > low) || !Double.isFinite(low) || !Double.isFinite(high)) return;
        double step = AtomSpectraSpectrogramPreviewView.niceAxisStep(
                (high - low) / Math.max(1.0, (double) renderedWidthPx / dpToPx(50)));
        if (!(step > 0) || !Double.isFinite(step)) return;
        float left = TIME_AXIS_WIDTH_PX, right = left + renderedWidthPx;
        String unit = calibrated ? getResources().getString(R.string.spg_kev) : "";
        float unitWidth = unit.isEmpty() ? 0 : paint.measureText(unit) + dpToPx(6);
        paint.setTextAlign(Paint.Align.CENTER);
        float previousRight = 0;
        for (double value = Math.ceil(low / step) * step; value <= high + step * 1e-6; value += step) {
            int lo = first, hi = last;
            while (lo < hi) {
                int mid = (lo + hi) / 2;
                double e = calibrated ? snapshot.channelToEnergy(segment, row, mid)
                        : snapshot.originalChannel(segment, row, mid);
                if (e < value) lo = mid + 1; else hi = mid;
            }
            float x = left + renderedWidthPx * (lo - first) / (float) Math.max(1, last - first);
            String label = Long.toString(Math.round(value));
            float half = paint.measureText(label) / 2;
            if (value + step == value) break;
            float labelX = Math.max(left + half, x);
            if (labelX + half > right - unitWidth || labelX - half < previousRight + dpToPx(3)) continue;
            canvas.drawLine(x, y, x, y + ENERGY_MAJOR_TICK_HEIGHT_PX, paint);
            canvas.drawText(label, labelX, axisLabelYpx(y), paint);
            previousRight = labelX + half;
        }
        if (!unit.isEmpty()) {
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(unit, right, axisLabelYpx(y), paint);
        }
        paint.setTextAlign(Paint.Align.LEFT);
    }
    // drawn in onDraw, not into the bitmap, so a status change needs no spectrogram re-render
    private void drawAcquisitionLabels(Canvas canvas) {
        int viewHeight = getHeight();
        int energyBaselineY = energyAxisBaselineYpx(viewHeight);
        if (energyBaselineY < PADDING_TOP_PX || energyBaselineY + CHANNEL_AXIS_HEIGHT_PX > viewHeight) {
            return;
        }
        Paint paint = acquisitionPaint;
        paint.setColor(Color.WHITE);
        float left = TIMESTAMP_MARGIN_LEFT_PX;
        float right = Math.min(TIME_AXIS_WIDTH_PX - dpToPx(4), getWidth());
        // The channel and energy scales share one footer. Split its left corner into two lines.
        float lineHeight = CHANNEL_AXIS_HEIGHT_PX / 2f;
        float rowsCenterY = energyBaselineY + lineHeight / 2;
        float statusCenterY = rowsCenterY + lineHeight;
        float statusLeft = recordingIntervalSeconds > 0 && !recordingFailed ? left + dpToPx(11) : left;

        int saved = canvas.save();
        canvas.clipRect(0, energyBaselineY, right, energyBaselineY + CHANNEL_AXIS_HEIGHT_PX);

        if (recordingIntervalSeconds > 0 && !recordingFailed) {
            if (spectrumRecording) {
                float radius = dpToPx(4);
                paint.setColor(Color.RED);
                canvas.drawCircle(left + radius, statusCenterY, radius, paint);
            } else {
                float barWidth = dpToPx(2.5f);
                float barHalfHeight = dpToPx(4);
                for (int i = 0; i < 2; i++) {
                    float barLeft = left + i * barWidth * 2;
                    canvas.drawRect(barLeft, statusCenterY - barHalfHeight,
                            barLeft + barWidth, statusCenterY + barHalfHeight, paint);
                }
            }
        }

        paint.setColor(Color.WHITE);
        drawAcquisitionLabel(canvas, paint, rowCountLabel, left, right, rowsCenterY);
        if (recordingFailed) paint.setColor(0xffff9a90);
        drawAcquisitionLabel(canvas, paint, statusLabel, statusLeft, right, statusCenterY);

        canvas.restoreToCount(saved);
    }

    private void drawAcquisitionLabel(Canvas canvas, Paint paint, String label, float left, float right, float centerY) {
        if (right <= left || label.isEmpty()) return;
        paint.setTextSize(TEXT_FONT_SIZE_PX);
        float lineHeight = CHANNEL_AXIS_HEIGHT_PX / 2f - dpToPx(1);
        float scale = Math.min(lineHeight / (paint.descent() - paint.ascent()),
                (right - left) / paint.measureText(label));
        if (scale < 1) paint.setTextSize(TEXT_FONT_SIZE_PX * scale);
        float baseline = centerY - (paint.ascent() + paint.descent()) / 2;
        canvas.drawText(label, left, baseline, paint);
    }

    private void renderGapLabels(Canvas canvas, HashSet<Integer> visibleGaps, int viewWidth, int spgViewHeight) {
        if (this.compactGaps || visibleGaps.isEmpty() || this.gapsMeta == null) {
            return;
        }

        Paint paint = new Paint();
        paint.setAntiAlias(true);
        paint.setColor(Color.WHITE);
        paint.setTextSize(TEXT_FONT_SIZE_PX);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);

        Paint.FontMetrics fm = paint.getFontMetrics();
        float lineHeight = fm.descent - fm.ascent;
        float centerX = TIME_AXIS_WIDTH_PX + (viewWidth - PADDING_RIGHT_PX - TIME_AXIS_WIDTH_PX) / 2f;
        float spgTop = PADDING_TOP_PX;
        float spgBottom = spgViewHeight + PADDING_TOP_PX;

        for (int gapIndex : visibleGaps) {
            GapMeta gap = this.gapsMeta.get(gapIndex);
            if (gap == null) {
                continue;
            }

            float middleY = PADDING_TOP_PX + timeY(gap.middleRow) - snappedVerticalOffsetPx();

            if (gap.mismatch != SegmentMismatch.NONE) {
                String warning;
                switch (gap.mismatch) {
                    case DEVICE:
                        warning = getResources().getString(R.string.spectrogram_gap_mismatch_device);
                        break;
                    case CALIBRATION:
                        warning = getResources().getString(R.string.spectrogram_gap_mismatch_calibration);
                        break;
                    case BOTH:
                    default:
                        warning = getResources().getString(R.string.spectrogram_gap_mismatch_both);
                        break;
                }
                // stack the two lines around the gap center
                paint.setColor(Color.WHITE);
                drawGapLabelLine(canvas, paint, gap.durationLabel, centerX, middleY - lineHeight / 2f, fm, spgTop, spgBottom);
                paint.setColor(GAP_MISMATCH_TEXT_COLOR);
                drawGapLabelLine(canvas, paint, warning, centerX, middleY + lineHeight / 2f, fm, spgTop, spgBottom);
            } else {
                paint.setColor(Color.WHITE);
                drawGapLabelLine(canvas, paint, gap.durationLabel, centerX, middleY, fm, spgTop, spgBottom);
            }
        }
    }

    // draws a single gap label line vertically centered on centerY, skipping it if it would cross the spectrogram area
    private void drawGapLabelLine(Canvas canvas, Paint paint, String text, float centerX, float centerY,
                                  Paint.FontMetrics fm, float spgTop, float spgBottom) {
        float baseline = centerY - (fm.ascent + fm.descent) / 2f;
        if (baseline + fm.ascent < spgTop || baseline + fm.descent > spgBottom) {
            // line would spill outside the spectrogram area (into padding/axes) - hide it
            return;
        }
        canvas.drawText(text, centerX, baseline, paint);
    }

    private void setVisibleRangeSnapshot(int virtualRowStart, int virtualRowEnd, int colBinStart, int colBinEnd) {
        // snapshot for hit-testing and listener
        VirtualRowMeta rowStartMeta = virtualRowsMeta[virtualRowStart];
        if (rowStartMeta.gapIndex >= 0) {
            // move forward until segment or boundary found
            while (++virtualRowStart <= virtualRowEnd && virtualRowStart < virtualRowsMeta.length) {
                rowStartMeta = virtualRowsMeta[virtualRowStart];
                if (rowStartMeta.segmentIndex >= 0) {
                    break;
                }
            }
        }
        if (rowStartMeta.segmentIndex >= 0) {
            this.visibleStartRow = new SelectionBound(rowStartMeta.segmentIndex, timeBinStart(rowStartMeta));
        } else {
            this.visibleStartRow = null;
        }

        VirtualRowMeta rowEndMeta = virtualRowsMeta[virtualRowEnd];
        if (rowEndMeta.gapIndex >= 0) {
            // The first visible row can be the only measured row above the gap, including index zero.
            while (--virtualRowEnd >= virtualRowStart) {
                rowEndMeta = virtualRowsMeta[virtualRowEnd];
                if (rowEndMeta.segmentIndex >= 0) {
                    break;
                }
            }
        }
        if (rowEndMeta.segmentIndex >= 0) {
            this.visibleEndRow = new SelectionBound(rowEndMeta.segmentIndex, segmentsData.get(rowEndMeta.segmentIndex).binEnd(rowEndMeta.segmentRowBinIndex, spectrumBinning));
        } else {
            this.visibleEndRow = null;
        }

        this.visibleStartChannel = getBinStart(colBinStart, channelBinning);
        this.visibleEndChannel = getBinEnd(colBinEnd, channelBinning,
            (snapshot == null ? 0 : snapshot.channelCount()) - 1);
    }

    private float sliceY(long global, boolean start) {
        SelectionBound row = snapshot.atRow(global);
        if (row == null) return global < snapshot.firstRow() ? -getHeight() : 2f * getHeight();
        return PADDING_TOP_PX + Math.round(timeY(virtualIndex(row) + (start ? 0 : 1)))
                - snappedVerticalOffsetPx();
    }

    private boolean inPlot(float y) {
        return y >= PADDING_TOP_PX && y <= spectrogramPlotBottomYpx(getHeight());
    }

    private float gripX(boolean start, boolean bg) {
        float inset = dpToPx(bg ? 28 : 16);
        return start ? TIME_AXIS_WIDTH_PX + inset : getWidth() - PADDING_RIGHT_PX - inset;
    }

    private float gripY(float y) {
        return Math.max(PADDING_TOP_PX + dpToPx(6), Math.min(y, spectrogramPlotBottomYpx(getHeight()) - dpToPx(6)));
    }

    private final Paint slicePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float startLabelY = Float.NaN, endLabelY = Float.NaN;

    private void placeSliceLabels() {
        // The range controls and overview carry the timestamps.
        startLabelY = endLabelY = Float.NaN;
    }

    private boolean overlapsSliceLabel(float top, float bottom) { return false; }

    private void drawSlice(Canvas c, boolean bg, boolean primary) {
        long first = regionEdge(bg, true), last = regionEdge(bg, false);
        if (first < 0 || last < first || (armed && pickingBackground == bg)) return;
        float y1 = sliceY(first, true), y2 = sliceY(last, false);
        int bottom = spectrogramPlotBottomYpx(getHeight()), right = getWidth() - PADDING_RIGHT_PX;
        if (y2 <= PADDING_TOP_PX || y1 >= bottom) return;
        int extension = bg ? 0xc070baff : 0xc0ffcc66;
        ratePlot.guide(c, y1, extension);
        ratePlot.guide(c, y2, extension);
        c.save();
        c.clipRect(TIME_AXIS_WIDTH_PX, PADDING_TOP_PX, right, bottom);
        Paint p = slicePaint;
        p.setStyle(Paint.Style.STROKE);
        float inset = dpToPx(bg ? 3 : 1);
        for (int pass = 0; pass < 2; pass++) {
            p.setColor(pass == 0 ? 0xff131719 : bg ? HANDLE_COLOR_BG : HANDLE_COLOR_FG);
            p.setStrokeWidth(dpToPx(pass == 0 ? 4 : 2));
            c.drawRect(TIME_AXIS_WIDTH_PX + inset, y1, right - inset, y2, p);
        }
        if (inPlot(y1)) drawGrip(c, bg, true, y1, Float.NaN, 0);
        if (inPlot(y2)) drawGrip(c, bg, false, y2, Float.NaN, 0);
        c.restore();
    }

    private void drawGrip(Canvas c, boolean bg, boolean start, float y, float labelY, long time) {
        Paint p = slicePaint;
        float x = gripX(start, bg), cy = gripY(y), w = dpToPx(11), h = dpToPx(5);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xff131719);
        c.drawRoundRect(x-w-dpToPx(1), cy-h-dpToPx(1), x+w+dpToPx(1), cy+h+dpToPx(1), dpToPx(3), dpToPx(3), p);
        p.setColor(bg ? HANDLE_COLOR_BG : HANDLE_COLOR_FG);
        c.drawRoundRect(x-w, cy-h, x+w, cy+h, dpToPx(3), dpToPx(3), p);
        p.setColor(0xff222836);
        p.setStrokeWidth(dpToPx(2));
        c.drawLine(x-dpToPx(5), cy, x+dpToPx(5), cy, p);
    }
    private void drawRegionHandles(Canvas canvas) {
        if (snapshot.source != null) {
            boolean bg = pickingBackground || sliceFirst() < 0;
            drawSlice(canvas, bg, true);
            drawSlice(canvas, !bg, false);
            return;
        }
        if (backgroundHandlesVisible && boundViewState.bgSelected) {
            drawLiveGrip(canvas, bgLeftHandleRow, true, true);
            drawLiveGrip(canvas, bgRightHandleRow, true, false);
        }
        if (boundViewState.fgSelected) {
            drawLiveGrip(canvas, fgLeftHandleRow, false, true);
            drawLiveGrip(canvas, fgRightHandleRow, false, false);
        }
    }

    private void drawLiveGrip(Canvas canvas, SelectionBound row, boolean bg, boolean start) {
        if (row == null || visibleStartRow == null || visibleEndRow == null) return;
        float y = rowToViewportYpx(row);
        if (row.compareTo(visibleStartRow) >= 0 && row.compareTo(visibleEndRow) <= 0) {
            slicePaint.setColor(bg ? HANDLE_COLOR_BG : HANDLE_COLOR_FG);
            slicePaint.setStrokeWidth(dpToPx(1));
            canvas.drawLine(TIME_AXIS_WIDTH_PX, y, getWidth() - PADDING_RIGHT_PX, y, slicePaint);
        }
        drawGrip(canvas, bg, start, y, Float.NaN, 0);
    }

    static int ironColor(double ratio) {
        return IRON_PALETTE[(int) Math.round(ratio * (IRON_PALETTE.length - 1))];
    }

    int[] paletteColors() {
        switch (palette) {
            case PALETTE_OCEAN:
                return OCEAN_PALETTE;
            case PALETTE_GLOW:
                return GLOW_PALETTE;
            case PALETTE_GRAY:
                return GRAY_PALETTE;
            case PALETTE_LIME:
                return LIME_PALETTE;
            case PALETTE_YELLOW:
                return YELLOW_PALETTE;
            default:
                return IRON_PALETTE;
        }
    }

    private String lutPalette, lutScale;


    private void updateColorBounds() {
        maxValue = colorBarMaxFraction * spectrogramMaxCps;
        minValue = signed ? -maxValue : colorBarMinFraction * spectrogramMaxCps;
    }

    // The transfer curve depends only on the palette and scale, even while dragging contrast.
    // Must be called after any of palette, scale, minValue or maxValue change.
    private void buildColorLut() {
        footerDirty = true;
        raster = null;
        tiles.evictAll();
        double range = this.maxValue - this.minValue;
        this.colorLutInvRange = range > 0 ? 1.0 / range : 0.0;
        String key = signed ? "signed" : palette;
        if (key.equals(lutPalette) && scale.equals(lutScale)) return;
        lutPalette = key;
        lutScale = scale;
        if (signed) {
            colorLut = new int[4097];
            for (int i = -2048; i <= 2048; i++) {
                double f = Math.abs(i / 2048.);
                if (SCALE_LOG.equals(scale)) f = Math.log1p(2048 * f) / Math.log(2049);
                else if (SCALE_SQRT.equals(scale)) f = Math.sqrt(f);
                colorLut[i + 2048] = i < 0 ? Color.rgb((int)(76*f), (int)(184*f), (int)(255*f))
                        : Color.rgb((int)Math.min(255, 430*f), (int)(215*f), (int)(70*f));
            }
            return;
        }
        int[] colors = paletteColors();
        int n = colors.length;
        int[] lut = new int[n];
        for (int i = 0; i < n; i++) {
            long colorIndex = i;
            switch (this.scale) {
                case AtomSpectraSpectrogramView.SCALE_LOG:
                    colorIndex = Math.round((Math.log(i + 1) / Math.log(n)) * (n - 1));
                    break;
                case AtomSpectraSpectrogramView.SCALE_SQRT:
                    colorIndex = Math.round((Math.sqrt(i) / Math.sqrt(n)) * (n - 1));
                    break;
                default:
                    break;
            }
            if (colorIndex > n - 1) {
                colorIndex = n - 1;
            }
            lut[i] = colors[(int) colorIndex];
        }
        this.colorLut = lut;
    }

    private int mapValueToColor(double value) {
        int[] lut = this.colorLut;
        if (signed && colorLutInvRange == 0) return lut[lut.length/2];
        int maxIndex = lut.length - 1;
        double v = value - this.minValue;
        if (v < 0) {
            v = 0;
        }
        long index = Math.round(v * this.colorLutInvRange * maxIndex);
        if (index > maxIndex) {
            index = maxIndex;
        }
        return lut[(int) index];
    }

    private static SimpleDateFormat createDateFormat() {
        SimpleDateFormat sdf = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
        sdf.setTimeZone(TimeZone.getDefault());

        return sdf;
    }

    private int dpToPx(float dp) {
        return ((int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, Resources.getSystem().getDisplayMetrics()));
    }
}
